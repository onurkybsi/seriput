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
import java.util.function.IntFunction;
import java.util.stream.IntStream;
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
        responseFrame(JSON_UTF8.typeId(), workload.valueBytes()));
  }

  static BenchmarkResult runPut(BenchmarkWorkload workload) throws IOException {
    return run(
        workload,
        ProtocolFrames.put(workload.key(), workload.value()),
        responseFrame(VOID.typeId(), new byte[0]));
  }

  static BenchmarkResult runDelete(BenchmarkWorkload workload) throws IOException {
    int totalRequests = workload.warmupRequests() + workload.measuredRequests();
    String prefix = workload.key() + "-delete-";
    var keys = IntStream.range(0, totalRequests).mapToObj(i -> prefix + i).iterator();
    try (var selector = Selector.open()) {
      var connections =
          openConnections(workload, selector, responseFrame(VOID.typeId(), new byte[0]));
      try {
        runPhase(
            totalRequests,
            selector,
            connections,
            _ -> ByteBuffer.wrap(ProtocolFrames.put(keys.next(), workload.value())),
            null);
        var deletes =
            IntStream.range(0, totalRequests)
                .mapToObj(i -> ProtocolFrames.delete(prefix + i))
                .toList()
                .iterator();
        return run(workload, 0, selector, connections, _ -> deletes.next());
      } finally {
        closeConnections(connections);
      }
    }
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
      var connections = openConnections(workload, selector, response);
      try {
        var requests = new ByteBuffer[workload.connections()];
        Arrays.setAll(requests, _ -> ByteBuffer.wrap(request));
        return run(
            workload,
            workload.valueBytes().length,
            selector,
            connections,
            i -> requests[i].rewind());
      } finally {
        closeConnections(connections);
      }
    }
  }

  private static List<ConnectionState> openConnections(
      BenchmarkWorkload workload, Selector selector, byte[] response) throws IOException {
    var connections = new ArrayList<ConnectionState>(workload.connections());
    for (int connIx = 0; connIx < workload.connections(); connIx++) {
      var channel = SocketChannel.open();
      channel.setOption(StandardSocketOptions.TCP_NODELAY, true);
      channel.configureBlocking(true);
      channel.connect(new InetSocketAddress(workload.host(), workload.port()));
      channel.configureBlocking(false);
      var connection = new ConnectionState(channel, connIx, response);
      var key = channel.register(selector, SelectionKey.OP_READ, connection);
      connection.key = key;
      connections.add(connection);
    }
    return connections;
  }

  private static BenchmarkResult run(
      BenchmarkWorkload workload,
      int valueBytes,
      Selector selector,
      List<ConnectionState> connections,
      IntFunction<ByteBuffer> requestExtractor)
      throws IOException {
    runPhase(workload.warmupRequests(), selector, connections, requestExtractor, null);
    long[] measurements = new long[workload.measuredRequests()];
    long startedNanos = System.nanoTime();
    runPhase(workload.measuredRequests(), selector, connections, requestExtractor, measurements);
    long elapsedNanos = System.nanoTime() - startedNanos;
    var histogram = new Histogram(1, MAX_TRACKABLE_LATENCY_MICROS, 3);
    for (long measurement : measurements) {
      histogram.recordValue(measurement);
    }
    return BenchmarkResult.from(workload, valueBytes, elapsedNanos, histogram);
  }

  @SuppressWarnings("null")
  private static void runPhase(
      int totalRequests,
      Selector selector,
      List<ConnectionState> connections,
      IntFunction<ByteBuffer> requestExtractor,
      long[] measurements)
      throws IOException {
    boolean measured = measurements != null;
    int remainingResponses = totalRequests;
    for (var conn : connections) {
      conn.remainingRequests = requestsForConnection(totalRequests, connections.size(), conn.index);
      if (conn.remainingRequests > 0) {
        conn.send(requestExtractor.apply(conn.index));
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
            connection.send(requestExtractor.apply(connection.index));
          }
        }
      }
    }
  }

  private static int requestsForConnection(int totalRequests, int connections, int connectionIx) {
    int base = totalRequests / connections;
    // Give one extra request to each connection with an index below the remainder.
    return base + (connectionIx < totalRequests % connections ? 1 : 0);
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

  private static byte[] responseFrame(byte valueType, byte[] value) {
    byte[] response = new byte[6 + value.length];
    response[0] = OK.status();
    response[1] = valueType;
    response[2] = (byte) (value.length >>> 24);
    response[3] = (byte) (value.length >>> 16);
    response[4] = (byte) (value.length >>> 8);
    response[5] = (byte) value.length;
    System.arraycopy(value, 0, response, 6, value.length);
    return response;
  }

  private static final class ConnectionState implements AutoCloseable {
    private final SocketChannel channel;
    private final int index; // Index of this connection in the list of all connections.
    private ByteBuffer request;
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

    private ConnectionState(SocketChannel channel, int index, byte[] expectedResponseBytes) {
      this.channel = channel;
      this.index = index;
      this.response = ByteBuffer.allocate(expectedResponseBytes.length);
      this.expectedResponseBytes = expectedResponseBytes;
    }

    private void send(ByteBuffer request) throws IOException {
      this.response.clear();
      this.request = request;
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
