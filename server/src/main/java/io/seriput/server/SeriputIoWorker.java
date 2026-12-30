package io.seriput.server;

import io.seriput.common.PooledByteBufferAllocator;
import java.io.IOException;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.SocketChannel;
import java.time.Duration;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ThreadFactory;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/** Owns and processes a subset of client connections on one dedicated event-loop thread. */
final class SeriputIoWorker implements AutoCloseable {
  private static final Logger LOGGER = LogManager.getLogger(SeriputIoWorker.class.getName());

  private final PooledByteBufferAllocator allocator;
  private final String name;
  private final Queue<SocketChannel> pendingConnections = new ConcurrentLinkedQueue<>();
  private final RequestHandler requestHandler;
  private final Selector selector;
  private final Thread workerThread;

  private volatile State state = State.READY;

  SeriputIoWorker(
      int workerIndex, PooledByteBufferAllocator allocator, RequestHandler requestHandler)
      throws IOException {
    this(workerIndex, allocator, requestHandler, Thread.ofPlatform().daemon(true).factory());
  }

  SeriputIoWorker(
      int workerIndex,
      PooledByteBufferAllocator allocator,
      RequestHandler requestHandler,
      ThreadFactory threadFactory)
      throws IOException {
    this.allocator = allocator;
    this.name = "seriput-io-worker-" + workerIndex;
    this.requestHandler = requestHandler;
    this.selector = Selector.open();
    this.workerThread = threadFactory.newThread(this::startEventLoop);
    this.workerThread.setName(this.name);
  }

  @Override
  public synchronized void close() {
    switch (this.state) {
      case READY -> closeBeforeRunning();
      case RUNNING -> {
        this.state = State.CLOSING;
        this.selector.wakeup();
        awaitTermination();
      }
      case CLOSING -> awaitTermination();
      case CLOSED -> {
        // Nothing to do.
      }
    }
  }

  // region Getter and setters
  // Visible for testing.
  Selector selector() {
    return this.selector;
  }

  // Visible for testing.
  State state() {
    return this.state;
  }

  // Visible for testing.
  Thread workerThread() {
    return this.workerThread;
  }

  // endregion

  synchronized void start() {
    if (this.state != State.READY) {
      throw new IllegalStateException("I/O worker %s isn't ready to start!".formatted(this.name));
    }
    this.state = State.RUNNING;
    try {
      this.workerThread.start();
    } catch (RuntimeException | Error cause) {
      try {
        closeBeforeRunning();
      } catch (RuntimeException | Error cleanupException) {
        cause.addSuppressed(cleanupException);
      }
      throw cause;
    }
  }

  synchronized void register(SocketChannel connection) {
    if (this.state != State.RUNNING) {
      closeQuietly(connection);
      throw new IllegalStateException("I/O worker isn't running!");
    }
    this.pendingConnections.add(connection);
    this.selector.wakeup();
  }

  private void startEventLoop() {
    LOGGER.info("I/O worker {} is being started...", this.name);
    try {
      while (this.state == State.RUNNING) {
        try {
          registerPendingConnections();
          this.selector.select(this::processKey);
        } catch (IOException e) {
          if (this.state == State.RUNNING) {
            LOGGER.error("Exception occurred in I/O worker!", e);
          }
        }
      }
    } finally {
      try {
        closeAll();
      } finally {
        this.state = State.CLOSED;
      }
    }
  }

  private void registerPendingConnections() {
    SocketChannel connection;
    while ((connection = this.pendingConnections.poll()) != null) {
      try {
        var key = connection.register(this.selector, SelectionKey.OP_READ);
        var client = SeriputClient.from(connection);
        key.attach(
            new SeriputConnection(this.allocator, client, connection, this.requestHandler, key));
      } catch (IOException | RuntimeException ex) {
        LOGGER.warn("Failed to register client connection!", ex);
        closeQuietly(connection);
      }
    }
  }

  // Visible for testing.
  void processKey(SelectionKey key) {
    if (!key.isValid() || !(key.attachment() instanceof SeriputConnection connection)) {
      return;
    }
    try {
      if (key.isReadable()) {
        connection.read();
      }
      if (key.isValid() && key.isWritable()) {
        connection.write();
      }
    } catch (RuntimeException e) {
      LOGGER.error("Exception occurred while processing a client request!", e);
      connection.close();
    }
  }

  private void closeAll() {
    LOGGER.info("I/O worker {} is being stopped...", this.name);
    try {
      for (var key : this.selector.keys()) {
        if (!(key.attachment() instanceof SeriputConnection connection)) {
          continue;
        }

        try { // NOSONAR
          connection.close();
        } catch (RuntimeException exception) {
          LOGGER.warn("Failed to close an I/O worker connection!", exception);
        }
      }
    } finally {
      SocketChannel pendingConnection;
      while ((pendingConnection = this.pendingConnections.poll()) != null) {
        closeQuietly(pendingConnection);
      }

      try {
        this.selector.close();
      } catch (IOException exception) {
        LOGGER.warn("Failed to close I/O worker selector!", exception);
      }
    }
    LOGGER.info("I/O worker {} is stopped!", this.name);
  }

  private void closeBeforeRunning() {
    this.state = State.CLOSING;
    try {
      closeAll();
    } finally {
      this.state = State.CLOSED;
    }
  }

  private void awaitTermination() {
    if (Thread.currentThread().equals(this.workerThread) || this.state == State.CLOSED) {
      return;
    }
    try {
      if (!this.workerThread.join(Duration.ofSeconds(5))) {
        LOGGER.warn("I/O worker {} could not be terminated in 5 seconds!", this.name);
      }
    } catch (InterruptedException _) {
      Thread.currentThread().interrupt();
      LOGGER.warn("Interrupted while waiting for I/O worker {} to stop!", this.name);
    }
  }

  private static void closeQuietly(SocketChannel connection) {
    try {
      connection.close();
    } catch (IOException _) {
      // The connection is already being discarded.
    }
  }

  enum State {
    READY,
    RUNNING,
    CLOSING,
    CLOSED,
  }
}
