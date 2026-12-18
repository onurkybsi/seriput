package io.seriput.server;

import io.seriput.common.PooledByteBufferAllocator;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.StandardSocketOptions;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;

/**
 * Manages the server lifecycle and accepts incoming connections.
 *
 * <p>In single-reactor mode, the server thread also manages client connections and performs I/O. In
 * multi-reactor mode, it delegates connection management and I/O to dedicated I/O workers.
 */
public final class SeriputServer implements AutoCloseable {
  // region Fields
  private static final Logger logger = LogManager.getLogger(SeriputServer.class);
  private final PooledByteBufferAllocator allocator;
  private final ServerSocketChannel channel;
  private final HashMap<SeriputClient, Collection<SeriputConnection>> connections = new HashMap<>();
  private final List<SeriputIoWorker> ioWorkers;
  private final boolean multiReactorIo;
  private final int port;
  private final RequestHandler requestHandler;
  private final Selector selector;
  private final Thread serverThread =
      Thread.ofPlatform().daemon(true).name("server").unstarted(this::startEventLoop);
  private final AtomicReference<State> state = new AtomicReference<>(State.READY);
  private int nextIoWorker;

  // endregion

  SeriputServer(
      PooledByteBufferAllocator allocator,
      ServerSocketChannel channel,
      List<SeriputIoWorker> ioWorkers,
      int port,
      RequestHandler requestHandler,
      Selector selector) {
    this.allocator = allocator;
    this.channel = channel;
    this.ioWorkers = ioWorkers;
    this.multiReactorIo = !ioWorkers.isEmpty();
    this.port = port;
    this.requestHandler = requestHandler;
    this.selector = selector;
  }

  public static SeriputServerBuilder builder(int port) {
    return new SeriputServerBuilder(port);
  }

  @Override
  public void close() throws Exception {
    if (this.state.compareAndSet(State.READY, State.CLOSED)) {
      closeResources(); // No connections to close, just close the resources.
      return;
    }
    if (!this.state.compareAndSet(State.RUNNING, State.CLOSING)) {
      return;
    }
    this.selector.wakeup();
    if (!this.serverThread.join(
        Duration.ofSeconds(5))) { // Wait for connections and resources to be closed...
      logger.warn("Server thread could not be terminated in 5 seconds!");
    }
  }

  /**
   * Starts the event loop if it's ready to start.
   *
   * @throws IllegalStateException if server state is other than {@code READY}
   */
  public void start() throws IOException {
    if (!this.state.compareAndSet(State.READY, State.RUNNING)) {
      throw new IllegalStateException("Server isn't ready to start!");
    }
    this.channel.configureBlocking(false);
    this.channel.register(this.selector, SelectionKey.OP_ACCEPT);
    this.channel.bind(new InetSocketAddress(port));
    this.ioWorkers.forEach(w -> w.start());
    this.serverThread.start();
  }

  /**
   * Blocks the current thread until the server gets closed.
   *
   * @throws InterruptedException if the current thread is interrupted
   */
  public void awaitShutdown() throws InterruptedException {
    this.serverThread.join();
  }

  // region Getter & setters, all visible for testing
  Map<SeriputClient, Collection<SeriputConnection>> connections() {
    return this.connections;
  }

  Selector selector() {
    return this.selector;
  }

  Thread serverThread() {
    return this.serverThread;
  }

  State state() {
    return this.state.get();
  }

  // endregion

  private void startEventLoop() {
    logger.info("Event loop is being started on {}...", this.port);
    while (State.RUNNING.equals(this.state.get())) {
      try {
        select();
      } catch (IOException e) {
        logger.error("Exception occurred when selecting keys!", e);
      }
    }

    logger.info("Event loop is being stopped...");
    closeConnections();
    closeResources();
    this.state.compareAndSet(State.CLOSING, State.CLOSED);
    logger.info("Event loop stopped!");
  }

  private void select() throws IOException { // NOSONAR
    this.selector.select(
        key -> {
          var connection = key.attachment() instanceof SeriputConnection client ? client : null;
          try {
            if (!key.isValid()) {
              return;
            }
            if (key.isAcceptable()) {
              accept(key);
            }
            // Reads and writes below are performed only in single reactor setup.
            if (connection == null) {
              return;
            }
            if (key.isReadable()) {
              connection.read();
            }
            if (key.isValid() && key.isWritable()) {
              connection.write();
            }
          } catch (Exception e) {
            logger.error("Exception occurred when processing key: {}", e.getMessage(), e);
            if (connection != null) {
              connection.close();
            }
          } finally {
            maybeRemoveClientConnection(connection);
          }
        });
  }

  private void accept(SelectionKey key) throws IOException {
    ServerSocketChannel serverChannel = (ServerSocketChannel) key.channel();
    SocketChannel connection = serverChannel.accept();
    if (connection == null) {
      return;
    }

    var client = SeriputClient.from(connection);
    if (this.multiReactorIo) { // Assign to an I/O worker for read & write.
      connection.configureBlocking(false);
      connection.setOption(StandardSocketOptions.TCP_NODELAY, true);
      this.ioWorkers.get(this.nextIoWorker).register(connection);
      this.nextIoWorker = (this.nextIoWorker + 1) % this.ioWorkers.size();
      logger.info("Connection assigned to I/O worker: {}", client);
    } else { // The read & write will be performed by server thread directly.
      connection.configureBlocking(false);
      connection.setOption(StandardSocketOptions.TCP_NODELAY, true);
      var connectionKey = connection.register(this.selector, SelectionKey.OP_READ);
      var seriputConnection =
          new SeriputConnection(this.allocator, client, connection, requestHandler, connectionKey);
      connectionKey.attach(seriputConnection);
      this.connections.computeIfAbsent(client, _ -> new HashSet<>()).add(seriputConnection);
      logger.info("Connection accepted: {}", client);
    }
  }

  private void maybeRemoveClientConnection(@Nullable SeriputConnection connection) {
    if (connection == null || connection.state() != SeriputConnection.State.CLOSED) {
      return;
    }
    var clientConnections = this.connections.get(connection.client());
    if (clientConnections == null) {
      return;
    }
    clientConnections.remove(connection);
    if (clientConnections.isEmpty()) {
      this.connections.remove(connection.client());
    }
  }

  // Closes server thread owned connections.
  // I/O worker owned connections are closed by the I/O workers themselves.
  private void closeConnections() {
    for (var clientConnections : this.connections.values()) {
      clientConnections.forEach(c -> c.close());
    }
    this.connections.clear();
  }

  private void closeResources() {
    this.ioWorkers.forEach(w -> w.close());
    try {
      this.channel.close();
    } catch (IOException exception) {
      logger.warn("Exception occurred while closing the server channel!", exception);
    }
    try {
      this.selector.close();
    } catch (IOException exception) {
      logger.warn("Exception occurred while closing the server selector!", exception);
    }
  }

  enum State {
    READY,
    RUNNING,
    CLOSING,
    CLOSED,
  }
}
