package io.seriput.server;

import static java.util.Collections.emptyList;
import static java.util.Objects.requireNonNull;

import io.seriput.common.PooledByteBufferAllocator;
import io.seriput.server.serialization.response.ResponseSerializer;
import java.io.Closeable;
import java.io.IOException;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.util.ArrayList;
import java.util.List;

/** Builds {@link SeriputServer} instances. */
public final class SeriputServerBuilder {
  private final int port;

  private int ioWorkerCount = 0;
  private RequestHandler requestHandler;

  SeriputServerBuilder(int port) {
    this.port = ensurePort(port);
  }

  public SeriputServerBuilder ioWorkerCount(int ioWorkerCount) {
    if (ioWorkerCount < 1) {
      throw new IllegalArgumentException("'ioWorkerCount' must be greater than zero!");
    }
    this.ioWorkerCount = ioWorkerCount;
    return this;
  }

  public SeriputServer build() throws IOException {
    var allocator = new PooledByteBufferAllocator();
    var requestHandler = // NOSONAR
        this.requestHandler == null
            ? new RequestHandlerImpl(new ResponseSerializer(allocator), emptyList())
            : this.requestHandler;
    ServerSocketChannel channel = null;
    Selector selector = null;
    List<SeriputIoWorker> ioWorkers = emptyList();
    try {
      channel = ServerSocketChannel.open();
      selector = Selector.open();
      ioWorkers = buildIoWorkers(this.ioWorkerCount, allocator, requestHandler);
      return new SeriputServer(
          allocator,
          channel,
          ioWorkers,
          this.port,
          requestHandler,
          selector,
          Thread.ofPlatform().daemon(true).name("server").factory());
    } catch (IOException | RuntimeException exception) {
      ioWorkers.forEach(w -> w.close());
      close(selector, exception);
      close(channel, exception);
      throw exception;
    }
  }

  // Visible for testing only.
  SeriputServerBuilder requestHandler(RequestHandler requestHandler) {
    this.requestHandler = requireNonNull(requestHandler, "'requestHandler' must not be null!");
    return this;
  }

  private static List<SeriputIoWorker> buildIoWorkers(
      int ioWorkerCount, PooledByteBufferAllocator allocator, RequestHandler requestHandler)
      throws IOException {
    if (ioWorkerCount < 2) {
      return emptyList();
    }
    var workers = new ArrayList<SeriputIoWorker>(ioWorkerCount);
    try {
      for (int workerIndex = 0; workerIndex < ioWorkerCount; workerIndex++) {
        workers.add(new SeriputIoWorker(workerIndex, allocator, requestHandler));
      }
      return List.copyOf(workers);
    } catch (IOException exception) {
      workers.forEach(w -> w.close());
      throw exception;
    }
  }

  private static void close(Closeable resource, Exception cause) {
    if (resource == null) {
      return;
    }
    try {
      resource.close();
    } catch (IOException exception) {
      cause.addSuppressed(exception);
    }
  }

  private static int ensurePort(int port) {
    if (port < 0 || port > 65_535) {
      throw new IllegalArgumentException("'port' must be between 0 and 65535!");
    }
    return port;
  }
}
