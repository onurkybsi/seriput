package io.seriput.server;

import static io.seriput.server.fixture.RequestFixtures.testGetRequestPayload;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.seriput.common.PooledByteBufferAllocator;
import io.seriput.server.serialization.response.ResponseSerializer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.time.Duration;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

final class SeriputIoWorkerTest {
  private static final int WORKER_INDEX = 1;
  private static final PooledByteBufferAllocator ALLOCATOR = new PooledByteBufferAllocator();
  private static final ResponseSerializer RESPONSE_SERIALIZER = new ResponseSerializer(ALLOCATOR);

  // Client side connection. Send request to the worker through this.
  private SocketChannel clientConnection;
  // Server side connection.
  private SocketChannel serverConnection;
  // Fake SeriputServer.
  private ServerSocketChannel server;
  private SeriputIoWorker underTest;

  @AfterEach
  void cleanUp() throws IOException {
    if (this.underTest != null) {
      this.underTest.close();
    }
    if (this.clientConnection != null) {
      this.clientConnection.close();
    }
    if (this.serverConnection != null) {
      this.serverConnection.close();
    }
    if (this.server != null) {
      this.server.close();
    }
  }

  @Nested
  final class Start {
    @Test
    void should_TransitionToRunning_When_Started() throws IOException {
      // given
      underTest = createWorker(requestHandler());

      // when
      assertThat(underTest.workerThread().getState()).isEqualTo(Thread.State.NEW);
      underTest.start();

      // then
      assertThat(underTest.state()).isEqualTo(SeriputIoWorker.State.RUNNING);
      assertThat(underTest.workerThread().getState()).isEqualTo(Thread.State.RUNNABLE);
    }

    @Test
    void should_CloseWorker_When_WorkerThreadStartFails() throws IOException {
      // given
      var expected = new OutOfMemoryError("thread launch");
      underTest =
          new SeriputIoWorker(
              WORKER_INDEX,
              ALLOCATOR,
              requestHandler(),
              task ->
                  new Thread(task) {
                    @Override
                    public void start() {
                      throw expected;
                    }
                  });

      // when
      var actual = catchThrowable(underTest::start);

      // then
      assertThat(actual).isSameAs(expected);
      assertThat(underTest.state()).isEqualTo(SeriputIoWorker.State.CLOSED);
      assertThat(underTest.selector().isOpen()).isFalse();
      assertThat(underTest.workerThread().getState()).isEqualTo(Thread.State.NEW);
      assertThat(catchThrowable(underTest::close)).isNull();
    }

    @Test
    void should_ThrowIllegalStateException_When_Running() throws IOException {
      // given
      underTest = createWorker(requestHandler());
      underTest.start(); // READY -> RUNNING

      // when & then
      assertThatThrownBy(underTest::start)
          .isInstanceOf(IllegalStateException.class)
          .hasMessage("I/O worker seriput-io-worker-1 isn't ready to start!");
    }

    @Test
    void should_ThrowIllegalStateException_When_Closing() throws IOException {
      // given
      var started = new Semaphore(0);
      var inProgress = new Semaphore(0);
      underTest =
          createWorker(
              (_, _, _) -> {
                started.release();
                inProgress.acquireUninterruptibly();
                return RESPONSE_SERIALIZER.notFound();
              });
      openConnection(true);
      underTest.start();
      underTest.register(serverConnection);
      clientConnection.write(ByteBuffer.wrap(testGetRequestPayload));
      await().atMost(Duration.ofSeconds(1)).until(started::tryAcquire);

      Thread.ofVirtual().start(underTest::close); // RUNNING -> CLOSING
      await()
          .atMost(Duration.ofSeconds(1))
          .untilAsserted(
              () -> assertThat(underTest.state()).isEqualTo(SeriputIoWorker.State.CLOSING));

      // when
      var actual = new AtomicReference<Throwable>();
      Thread startingThread =
          Thread.ofVirtual()
              .start(
                  () -> {
                    try {
                      underTest.start();
                    } catch (Throwable throwable) {
                      actual.set(throwable);
                    }
                  });

      try {
        await()
            .atMost(Duration.ofSeconds(1))
            .untilAsserted(
                () -> assertThat(startingThread.getState()).isEqualTo(Thread.State.BLOCKED));
      } finally {
        inProgress.release();
      }

      // then
      await()
          .atMost(Duration.ofSeconds(1))
          .untilAsserted(() -> assertThat(startingThread.isAlive()).isFalse());
      assertThat(actual.get())
          .isInstanceOf(IllegalStateException.class)
          .hasMessage("I/O worker seriput-io-worker-1 isn't ready to start!");
    }

    @Test
    void should_ThrowIllegalStateException_When_Closed() throws IOException {
      // given
      underTest = createWorker(requestHandler());
      underTest.close(); // RUNNING -> CLOSING -> CLOSED

      // when & then
      assertThatThrownBy(underTest::start)
          .isInstanceOf(IllegalStateException.class)
          .hasMessage("I/O worker seriput-io-worker-1 isn't ready to start!");
    }
  }

  @Nested
  final class Register {
    @Test
    void should_RegisterConnectionChannelToWorkerSelector() throws IOException {
      // given
      underTest = createWorker(requestHandler());
      openConnection(true);
      underTest.start();

      // when
      underTest.register(serverConnection);

      // then
      await()
          .atMost(Duration.ofSeconds(1))
          .untilAsserted(() -> assertThat(serverConnection.isRegistered()).isTrue());
    }

    @Test
    void should_CloseConnectionAndThrowIllegalStateException_When_Ready() throws IOException {
      // given
      underTest = createWorker(requestHandler());
      openConnection(true);

      // when & then
      assertThatThrownBy(() -> underTest.register(serverConnection))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage("I/O worker isn't running!");
      assertThat(serverConnection.isOpen()).isFalse();
    }

    @Test
    void should_CloseConnectionAndThrowIllegalStateException_When_Closed() throws IOException {
      // given
      underTest = createWorker(requestHandler());
      openConnection(true);
      underTest.close();

      // when & then
      assertThatThrownBy(() -> underTest.register(serverConnection))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage("I/O worker isn't running!");
      assertThat(serverConnection.isOpen()).isFalse();
    }
  }

  @Nested
  @ExtendWith(MockitoExtension.class)
  final class EventLoop {
    @Test
    void should_ReadFromRegisteredConnection_When_Readable() throws IOException {
      // given
      var requestHandled = new Semaphore(0);
      underTest =
          createWorker(
              (_, _, _) -> {
                requestHandled.release();
                return RESPONSE_SERIALIZER.notFound();
              });
      openConnection(true);
      underTest.start();
      underTest.register(serverConnection);

      // when - serverConnection is readable now.
      clientConnection.write(ByteBuffer.wrap(testGetRequestPayload));

      // then
      await().atMost(Duration.ofSeconds(1)).until(requestHandled::tryAcquire);
    }

    @Test
    void should_WriteToRegisteredConnection_When_Writable(
        @Mock SelectionKey key, @Mock SeriputConnection connection) throws IOException {
      // given
      underTest = createWorker(requestHandler());
      when(key.attachment()).thenReturn(connection);
      when(key.isReadable()).thenReturn(false);
      when(key.isValid()).thenReturn(true);
      when(key.isWritable()).thenReturn(true);

      // when
      underTest.processKey(key);

      // then
      verify(connection).write();
      verify(connection, never()).read();
    }

    @Test
    void should_CloseRegisteredConnection_When_ExceptionOccuredDuringProcessing()
        throws IOException {
      // given
      underTest = createWorker((_, _, _) -> throwRuntimeException());
      openConnection(true);
      underTest.start();
      underTest.register(serverConnection);

      // when
      clientConnection.write(ByteBuffer.wrap(testGetRequestPayload));

      // then
      await()
          .atMost(Duration.ofSeconds(1))
          .untilAsserted(() -> assertThat(serverConnection.isOpen()).isFalse());
    }

    @Test
    void should_CloseRegisteredConnection_When_ClientDisconnects() throws IOException {
      // given
      underTest = createWorker(requestHandler());
      openConnection(true);
      underTest.start();
      underTest.register(serverConnection);

      // when
      clientConnection.close();

      // then
      await()
          .atMost(Duration.ofSeconds(1))
          .untilAsserted(() -> assertThat(serverConnection.isOpen()).isFalse());
    }
  }

  @Nested
  final class Close {
    @Test
    void should_CloseSelector_WhenReady() throws IOException {
      // given
      underTest = createWorker(requestHandler());

      // when
      underTest.close();

      // then
      assertThat(underTest.selector().isOpen()).isFalse();
      assertThat(underTest.state()).isEqualTo(SeriputIoWorker.State.CLOSED);
    }

    @Test
    void should_SetClosingAndAwaitWorkerForTermination_WhenRunning() throws IOException {
      // given
      var started = new Semaphore(0);
      var inProgress = new Semaphore(0);
      underTest =
          createWorker(
              (_, _, _) -> {
                started.release();
                inProgress.acquireUninterruptibly();
                return RESPONSE_SERIALIZER.notFound();
              });
      openConnection(true);
      underTest.start();
      underTest.register(serverConnection);
      clientConnection.write(ByteBuffer.wrap(testGetRequestPayload));
      await().atMost(Duration.ofSeconds(1)).until(started::tryAcquire);

      // when
      Thread closingThread = Thread.ofVirtual().start(underTest::close);

      try {
        // then
        await()
            .atMost(Duration.ofSeconds(1))
            .untilAsserted(
                () -> assertThat(underTest.state()).isEqualTo(SeriputIoWorker.State.CLOSING));
        assertThat(closingThread.isAlive()).isTrue();
        assertThat(underTest.workerThread().isAlive()).isTrue();
      } finally {
        inProgress.release();
      }
      await()
          .atMost(Duration.ofSeconds(1))
          .untilAsserted(
              () -> {
                assertThat(closingThread.isAlive()).isFalse();
                assertThat(underTest.workerThread().isAlive()).isFalse();
                assertThat(underTest.state()).isEqualTo(SeriputIoWorker.State.CLOSED);
              });
    }

    @Test
    void should_AwaitClosure_When_Closing() throws IOException {
      // given
      var inProgress = new Semaphore(0);
      var started = new Semaphore(0);
      underTest =
          createWorker(
              (_, _, _) -> {
                started.release();
                inProgress.acquireUninterruptibly();
                return RESPONSE_SERIALIZER.notFound();
              });
      openConnection(true);
      underTest.start();
      underTest.register(serverConnection);
      clientConnection.write(ByteBuffer.wrap(testGetRequestPayload));
      await().atMost(Duration.ofSeconds(1)).until(started::tryAcquire);
      Thread.ofVirtual().start(underTest::close);
      await()
          .atMost(Duration.ofSeconds(1))
          .untilAsserted(
              () -> assertThat(underTest.state()).isEqualTo(SeriputIoWorker.State.CLOSING));

      // when
      Thread closingThread = Thread.ofVirtual().start(underTest::close);

      // then
      try {
        // Waiting for first close call to complete.
        await()
            .atMost(Duration.ofSeconds(1))
            .untilAsserted(
                () -> assertThat(closingThread.getState()).isEqualTo(Thread.State.BLOCKED));
        assertThat(underTest.state()).isEqualTo(SeriputIoWorker.State.CLOSING);
      } finally {
        inProgress.release();
      }
      await()
          .atMost(Duration.ofSeconds(1))
          .untilAsserted(
              () -> {
                assertThat(closingThread.isAlive()).isFalse();
                assertThat(underTest.state()).isEqualTo(SeriputIoWorker.State.CLOSED);
              });
    }

    @Test
    void should_DoNothing_When_Closed() throws IOException {
      // given
      underTest = createWorker(requestHandler());
      underTest.close();

      // when & then
      assertThatNoException().isThrownBy(underTest::close);
      assertThat(underTest.state()).isEqualTo(SeriputIoWorker.State.CLOSED);
    }
  }

  private void openConnection(boolean nonBlocking) throws IOException {
    this.server = ServerSocketChannel.open();
    this.server.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
    this.clientConnection = SocketChannel.open(this.server.getLocalAddress());
    this.serverConnection = this.server.accept();
    this.serverConnection.configureBlocking(!nonBlocking);
  }

  private static SeriputIoWorker createWorker(RequestHandler requestHandler) throws IOException {
    return new SeriputIoWorker(WORKER_INDEX, ALLOCATOR, requestHandler);
  }

  private static RequestHandler requestHandler() {
    return (_, _, _) -> RESPONSE_SERIALIZER.notFound();
  }

  private static ByteBuffer throwRuntimeException() {
    throw new IllegalStateException("Failed to process!");
  }
}
