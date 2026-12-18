package io.seriput.server;

import static io.seriput.server.serialization.request.RequestDeserializer.frameSize;
import static io.seriput.server.serialization.request.RequestDeserializer.headerSize;

import io.seriput.common.PooledByteBufferAllocator;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.SelectionKey;
import java.nio.channels.SocketChannel;
import java.util.ArrayDeque;
import java.util.Queue;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Manages a single connection on its owning selector thread.
 *
 * <p>Each connection is owned exclusively by either the server thread or one I/O worker thread. All
 * connection operations and lifecycle transitions are performed by that owner, so instances are not
 * thread-safe and do not need to be. A connection must not be accessed concurrently or transferred
 * between owner threads.
 */
final class SeriputConnection {
  private static final Logger LOGGER = LogManager.getLogger(SeriputConnection.class.getName());

  private final PooledByteBufferAllocator allocator;
  private final SeriputClient client;
  private final SocketChannel connection;
  private final Queue<ByteBuffer> outbound = new ArrayDeque<>();
  // TODO: Make the 8 KB capacity configurable.
  private final ByteBuffer readBuffer = ByteBuffer.allocate(8192);
  private final RequestHandler requestHandler;
  private final SelectionKey selectionKey;
  private volatile State state = State.OPEN;

  SeriputConnection(
      PooledByteBufferAllocator allocator,
      SeriputClient client,
      SocketChannel connection,
      RequestHandler requestHandler,
      SelectionKey selectionKey) {
    this.allocator = allocator;
    this.client = client;
    this.connection = connection;
    this.requestHandler = requestHandler;
    this.selectionKey = selectionKey;
  }

  // region Getter and setters
  SeriputClient client() {
    return this.client;
  }

  // Visible for testing.
  SocketChannel connection() {
    return this.connection;
  }

  // Visible for testing.
  Queue<ByteBuffer> outbound() {
    return this.outbound;
  }

  State state() {
    return this.state;
  }

  // endregion

  /** Reads and processes every complete request currently available from the connection. */
  void read() {
    try {
      if (this.connection.read(this.readBuffer) == -1) {
        this.state = State.CLOSING;
        return;
      }

      this.readBuffer.flip();
      while (this.readBuffer.remaining() >= headerSize()) {
        int requestFrameSize = frameSize(this.readBuffer, this.readBuffer.capacity());
        if (this.readBuffer.remaining() < requestFrameSize) {
          break;
        }
        int frameOffset = this.readBuffer.arrayOffset() + this.readBuffer.position();
        ByteBuffer response =
            this.requestHandler.handle(this.readBuffer.array(), frameOffset, requestFrameSize);
        this.readBuffer.position(this.readBuffer.position() + requestFrameSize);
        if (!publish(response)) {
          break;
        }
      }
      this.readBuffer.compact();
    } catch (IOException | RuntimeException exception) {
      LOGGER.error("Exception occurred while reading from a connection!", exception);
      this.state = State.CLOSING;
    }
  }

  /** Writes every queued response accepted by the connection's send buffer. */
  void write() {
    try {
      ByteBuffer response;
      while ((response = this.outbound.peek()) != null) {
        this.connection.write(response);
        if (response.hasRemaining()) {
          return;
        }
        this.outbound.remove();
        this.allocator.release(response);
      }
      // Remove write interest
      this.selectionKey.interestOps(this.selectionKey.interestOps() & ~SelectionKey.OP_WRITE);
    } catch (IOException | RuntimeException exception) {
      handleWriteFailure(exception);
    }
  }

  void close() {
    if (this.state == State.CLOSED) {
      return;
    }

    this.state = State.CLOSED;
    this.selectionKey.cancel();
    try {
      this.connection.close();
    } catch (IOException exception) {
      LOGGER.debug("Exception occurred while closing a connection.", exception);
    }

    ByteBuffer response;
    while ((response = this.outbound.poll()) != null) {
      this.allocator.release(response);
    }
  }

  private boolean publish(ByteBuffer response) {
    try {
      if (this.outbound.isEmpty()) {
        this.connection.write(response);
        if (!response.hasRemaining()) {
          this.allocator.release(response);
          return true;
        }
      }
      this.outbound.add(response);
      // Add write interest
      this.selectionKey.interestOps(this.selectionKey.interestOps() | SelectionKey.OP_WRITE);
      return true;
    } catch (IOException exception) {
      this.allocator.release(response);
      handleWriteFailure(exception);
      return false;
    }
  }

  private void handleWriteFailure(Exception exception) {
    if (exception instanceof ClosedChannelException) {
      LOGGER.warn("Client closed the connection! Outbound queue size: {}", this.outbound.size());
    } else {
      LOGGER.error("Exception occurred while writing to connection!", exception);
    }
    this.state = State.CLOSING;
  }

  enum State {
    OPEN,
    CLOSING,
    CLOSED,
  }
}
