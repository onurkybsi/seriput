package io.seriput.benchmark;

import static io.seriput.benchmark.ResponseValidator.readAndValidate;
import static io.seriput.common.serialization.response.ResponseStatus.OK;
import static io.seriput.common.serialization.response.ResponseValueType.JSON_UTF8;
import static io.seriput.common.serialization.response.ResponseValueType.VOID;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.StandardSocketOptions;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.SocketChannel;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.HdrHistogram.Histogram;

final class NioBenchmarkRunner {
  private static final long MAX_TRACKABLE_LATENCY_MICROS = TimeUnit.SECONDS.toMicros(10);

  private NioBenchmarkRunner() {}

  static BenchmarkResult runGet(BenchmarkWorkload workload) throws IOException {
    byte[] putRequest = ProtocolFrames.put(workload.key(), workload.value());
    var expectedPutResponse = new ExpectedResponse(OK.status(), VOID.typeId(), new byte[0]);
    seedValue(workload, putRequest, expectedPutResponse);
    return run(
        workload,
        ProtocolFrames.get(workload.key()),
        responseFrame(JSON_UTF8.typeId(), workload.payload()));
  }

  static BenchmarkResult runPut(BenchmarkWorkload workload) throws IOException {
    return run(
        workload,
        ProtocolFrames.put(workload.key(), workload.value()),
        responseFrame(VOID.typeId(), new byte[0]));
  }

  private static void seedValue(
      BenchmarkWorkload workload, byte[] putRequest, ExpectedResponse expected) throws IOException {
    int timeoutMillis = Math.toIntExact(workload.socketTimeout().toMillis());
    try (var socket = new Socket()) { // NOSONAR
      socket.setTcpNoDelay(true);
      socket.setSoTimeout(timeoutMillis);
      socket.connect(new InetSocketAddress(workload.host(), workload.port()), timeoutMillis);
      var output = socket.getOutputStream();
      output.write(putRequest);
      output.flush();
      readAndValidate(socket.getInputStream(), expected);
    }
  }

  private static BenchmarkResult run(BenchmarkWorkload workload, byte[] request, byte[] response)
      throws IOException {
    try (var selector = Selector.open()) {
      var connections = openConnections(workload, selector, request, response);
      try {
        runPhase(selector, connections, null);
        long[] measurements = new long[workload.measuredRequests()];
        long startedNanos = System.nanoTime();
        runPhase(selector, connections, measurements);
        long elapsedNanos = System.nanoTime() - startedNanos;
        var histogram = new Histogram(1, MAX_TRACKABLE_LATENCY_MICROS, 3);
        for (long measurement : measurements) {
          histogram.recordValue(measurement);
        }
        return BenchmarkResult.from(workload, elapsedNanos, histogram);
      } finally {
        closeConnections(connections);
      }
    }
  }

  private static List<ConnectionState> openConnections(
      BenchmarkWorkload workload, Selector selector, byte[] request, byte[] response)
      throws IOException {
    var connections = new ArrayList<ConnectionState>(workload.connections());
    for (int connIx = 0; connIx < workload.connections(); connIx++) {
      var channel = SocketChannel.open();
      channel.setOption(StandardSocketOptions.TCP_NODELAY, true);
      channel.configureBlocking(true);
      channel.connect(new InetSocketAddress(workload.host(), workload.port()));
      channel.configureBlocking(false);
      var connection =
          new ConnectionState(
              channel,
              requestsForConnection(workload.warmupRequests(), workload.connections(), connIx),
              requestsForConnection(workload.measuredRequests(), workload.connections(), connIx),
              request,
              response);
      var key = channel.register(selector, SelectionKey.OP_READ, connection);
      connection.key = key;
      connections.add(connection);
    }
    return connections;
  }

  private static int requestsForConnection(
      int totalRequests, int connections, int connectionIndex) {
    int base = totalRequests / connections;
    // Give one extra request to each connection with an index below the remainder.
    return base + (connectionIndex < totalRequests % connections ? 1 : 0);
  }

  @SuppressWarnings("null")
  private static void runPhase(
      Selector selector, List<ConnectionState> connections, long[] measurements)
      throws IOException {
    boolean measured = measurements != null;
    int remainingResponses = 0;
    for (var conn : connections) {
      conn.startPhase(measured);
      remainingResponses += conn.remainingRequests;
      if (conn.remainingRequests > 0) {
        conn.send();
      }
    }

    int measurementIx = 0;
    while (remainingResponses > 0) {
      if (selector.selectNow() == 0) {
        Thread.onSpinWait();
        continue;
      }

      var selectedKeys = selector.selectedKeys().iterator();
      while (selectedKeys.hasNext()) {
        var key = selectedKeys.next();
        selectedKeys.remove();
        var connection = (ConnectionState) key.attachment();
        if (key.isWritable()) {
          connection.writePending();
        }
        if (key.isReadable() && connection.readResponse(measured)) {
          if (measured) {
            measurements[measurementIx++] = connection.measuredLatencyMicros;
          }
          remainingResponses--;
          connection.remainingRequests--;
          if (connection.remainingRequests > 0) {
            connection.send();
          }
        }
      }
    }
  }

  private static void closeConnections(List<ConnectionState> connections) {
    for (ConnectionState connection : connections) {
      try {
        connection.close();
      } catch (IOException _) {
        // The benchmark result or original failure is more useful than a close failure.
      }
    }
  }

  private static byte[] responseFrame(byte valueType, byte[] payload) {
    byte[] response = new byte[6 + payload.length];
    response[0] = OK.status();
    response[1] = valueType;
    response[2] = (byte) (payload.length >>> 24);
    response[3] = (byte) (payload.length >>> 16);
    response[4] = (byte) (payload.length >>> 8);
    response[5] = (byte) payload.length;
    System.arraycopy(payload, 0, response, 6, payload.length);
    return response;
  }

  private static final class ConnectionState implements AutoCloseable {
    private final SocketChannel channel;
    private final int measuredRequests;
    private final int warmupRequests;
    private final ByteBuffer request;
    private final ByteBuffer response;
    private final byte[] expectedResponseBytes;
    private SelectionKey key;
    private long requestStartedNanos;
    private long measuredLatencyMicros;
    private int remainingRequests;

    @Override
    public void close() throws IOException {
      this.channel.close();
    }

    private ConnectionState(
        SocketChannel channel,
        int warmupRequests,
        int measuredRequests,
        byte[] request,
        byte[] expectedResponseBytes) {
      this.channel = channel;
      this.measuredRequests = measuredRequests;
      this.warmupRequests = warmupRequests;
      this.request = ByteBuffer.wrap(request);
      this.response = ByteBuffer.allocate(expectedResponseBytes.length);
      this.expectedResponseBytes = expectedResponseBytes;
    }

    private void startPhase(boolean measured) {
      this.remainingRequests = measured ? this.measuredRequests : this.warmupRequests;
    }

    private void send() throws IOException {
      this.response.clear();
      this.request.rewind();
      this.requestStartedNanos = System.nanoTime();
      writePending();
    }

    private void writePending() throws IOException {
      this.channel.write(this.request);
      this.key.interestOps(
          this.request.hasRemaining() ? SelectionKey.OP_WRITE : SelectionKey.OP_READ);
    }

    private boolean readResponse(boolean measured) throws IOException {
      if (this.channel.read(this.response) == -1) {
        throw new IOException("Server closed a benchmark connection");
      }
      if (this.response.hasRemaining()) {
        return false;
      }
      long measureNanos = System.nanoTime() - this.requestStartedNanos;
      if (!Arrays.equals(this.response.array(), this.expectedResponseBytes)) {
        throw new ProtocolException("Unexpected response payload");
      }
      if (measured) {
        this.measuredLatencyMicros =
            Math.min(
                Math.max(1, TimeUnit.NANOSECONDS.toMicros(measureNanos)),
                MAX_TRACKABLE_LATENCY_MICROS);
      }
      return true;
    }
  }
}
