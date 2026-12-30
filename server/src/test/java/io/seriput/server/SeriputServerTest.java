package io.seriput.server;

import static io.seriput.server.fixture.RequestFixtures.testGetRequestPayload;
import static java.net.InetAddress.getLoopbackAddress;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import io.seriput.common.HeapByteBufferAllocator;
import io.seriput.common.PooledByteBufferAllocator;
import io.seriput.common.serialization.request.KeyType;
import io.seriput.common.serialization.request.RequestSerializer;
import io.seriput.common.serialization.request.ValueType;
import io.seriput.server.fixture.SeriputClient;
import io.seriput.server.serialization.response.ResponseSerializer;
import java.io.IOException;
import java.net.BindException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.ObjectNode;

final class SeriputServerTest {
  private static final int SERVER_PORT = 8080;
  private static final ThreadFactory SERVER_THREAD_FACTORY =
      Thread.ofPlatform().daemon(true).name("server").factory();
  private static final RequestSerializer<String, ObjectNode> requestSerializer =
      RequestSerializer.build(KeyType.UTF8, ValueType.JSON_UTF8, new HeapByteBufferAllocator());
  private static final ResponseSerializer responseSerializer =
      new ResponseSerializer(new HeapByteBufferAllocator());

  private RequestHandler requestHandler;
  private SeriputServer underTest;

  @BeforeEach
  void setUp() throws Exception {
    this.requestHandler = mock(RequestHandler.class);
    when(requestHandler.handle(any(), anyInt(), anyInt())).thenReturn(responseSerializer.ok());
    this.underTest =
        SeriputServer.builder(SERVER_PORT).ioWorkerCount(1).requestHandler(requestHandler).build();
  }

  @AfterEach
  void cleanUp() throws Exception {
    if (this.underTest != null) {
      try {
        this.underTest.close();
      } finally {
        this.underTest.awaitShutdown();
      }
    }
  }

  @Nested
  final class Lifecycle {
    @Test
    void should_Transition_From_READY_To_RUNNING_When_Start() throws IOException {
      // given

      // when & then
      assertThat(underTest.state()).isEqualTo(SeriputServer.State.READY);
      underTest.start();
      assertThat(underTest.state()).isEqualTo(SeriputServer.State.RUNNING);
    }

    @Test
    void should_Throw_IllegalStateExceptionOnStart_When_ServerIsAlreadyRunning()
        throws IOException {
      // given
      underTest.start();

      // when & then
      assertThatThrownBy(() -> underTest.start())
          .isInstanceOf(IllegalStateException.class)
          .hasMessage("Server isn't ready to start!");
    }

    @Test
    void should_CloseServer_When_PortIsInUse() throws Exception {
      // given
      var allocator = new PooledByteBufferAllocator();
      try (var occupied = ServerSocketChannel.open().bind(new InetSocketAddress(0));
          var channel = ServerSocketChannel.open();
          var selector = Selector.open();
          var worker = new SeriputIoWorker(0, allocator, requestHandler)) {
        var workers = List.of(worker);
        var port = ((InetSocketAddress) occupied.getLocalAddress()).getPort();
        var underTest =
            new SeriputServer(
                allocator, channel, workers, port, requestHandler, selector, SERVER_THREAD_FACTORY);

        // when
        var actual = catchThrowable(underTest::start);

        // then
        assertThat(actual).isInstanceOf(BindException.class);
        assertFailedStartup(underTest, channel, workers);
      }
    }

    @Test
    void should_CloseAllWorkers_When_SecondWorkerFailsToStart() throws Exception {
      // given
      var allocator = new PooledByteBufferAllocator();
      var expected = new IllegalStateException("worker launch");
      ThreadFactory factory =
          task ->
              new Thread(task) {
                @Override
                public void start() {
                  throw expected;
                }
              };
      try (var channel = ServerSocketChannel.open();
          var selector = Selector.open();
          var first = new SeriputIoWorker(0, allocator, requestHandler);
          var second = new SeriputIoWorker(1, allocator, requestHandler, factory);
          var third = new SeriputIoWorker(2, allocator, requestHandler)) {
        var workers = List.of(first, second, third);
        var underTest =
            new SeriputServer(
                allocator, channel, workers, 0, requestHandler, selector, SERVER_THREAD_FACTORY);

        // when
        var actual = catchThrowable(underTest::start);

        // then
        assertThat(actual).isSameAs(expected);
        assertFailedStartup(underTest, channel, workers);
        assertThat(first.workerThread().getState()).isEqualTo(Thread.State.TERMINATED);
        assertThat(third.workerThread().getState()).isEqualTo(Thread.State.NEW);
      }
    }

    @Test
    @SuppressWarnings("java:S1117")
    void should_CloseResources_When_ClosedBeforeStart() throws Exception {
      // given
      var allocator = new PooledByteBufferAllocator();
      try (var channel = ServerSocketChannel.open();
          var selector = Selector.open();
          var firstWorker = new SeriputIoWorker(0, allocator, requestHandler);
          var secondWorker = new SeriputIoWorker(1, allocator, requestHandler)) {
        var workers = List.of(firstWorker, secondWorker);
        var underTest =
            new SeriputServer(
                allocator, channel, workers, 0, requestHandler, selector, SERVER_THREAD_FACTORY);

        // when
        underTest.close();

        // then
        assertThat(underTest.state()).isEqualTo(SeriputServer.State.CLOSED);
        assertThat(channel.isOpen()).isFalse();
        assertThat(selector.isOpen()).isFalse();
        for (var worker : workers) {
          assertThat(worker.state()).isEqualTo(SeriputIoWorker.State.CLOSED);
          assertThat(worker.selector().isOpen()).isFalse();
        }
      }
    }

    @Test
    void awaitShutdown_should_Block_UntilServerIsClosed() throws IOException, InterruptedException {
      // given
      long serverStart = System.currentTimeMillis();
      underTest.start();
      Thread.ofVirtual()
          .start(
              () -> {
                try {
                  Thread.sleep(250);
                  underTest.close();
                } catch (Exception e) {
                  throw new RuntimeException(e);
                }
              });

      // then
      underTest.awaitShutdown();

      // then
      assertThat(underTest.state()).isEqualTo(SeriputServer.State.CLOSED);
      assertThat(System.currentTimeMillis() - serverStart).isGreaterThanOrEqualTo(250);
    }

    private static void assertFailedStartup(
        SeriputServer underTest, ServerSocketChannel channel, List<SeriputIoWorker> workers)
        throws Exception {
      assertThat(underTest.state()).isEqualTo(SeriputServer.State.CLOSED);
      assertThat(channel.isOpen()).isFalse();
      assertThat(underTest.selector().isOpen()).isFalse();
      assertThat(underTest.serverThread().getState()).isEqualTo(Thread.State.NEW);
      for (var worker : workers) {
        assertThat(worker.state()).isEqualTo(SeriputIoWorker.State.CLOSED);
        assertThat(worker.selector().isOpen()).isFalse();
        assertThat(worker.workerThread().isAlive()).isFalse();
      }
      underTest.close();
      underTest.close();
      assertThat(catchThrowable(underTest::start)).isInstanceOf(IllegalStateException.class);
    }
  }

  @Nested
  final class ConnectionAcceptance {
    @Test
    void should_Register_ConnectionsToServerSelector_When_SingleReactorMode() throws Exception {
      // given
      underTest.start();
      var client = SeriputClient.of("localhost", SERVER_PORT);

      // when & then
      await()
          .atMost(Duration.ofSeconds(1))
          .untilAsserted(
              () -> {
                assertThat(client.tryToConnect()).isTrue();
                assertThat(client.isConnected()).isTrue();
                var connections = underTest.connections().entrySet();
                assertThat(connections).hasSize(1);
                var seriputClient = connections.stream().findFirst().orElseThrow();
                assertThat(seriputClient.getKey().address().getHostName()).isEqualTo("localhost");
                assertThat(seriputClient.getKey().port()).isEqualTo(client.localPort());
                assertThat(seriputClient.getValue()).hasSize(1);
              });
      client.close();
    }

    @Test
    void should_Register_ConnectionsAsReadable_When_SingleReactorMode() throws IOException {
      // given
      underTest.start();
      var client = SeriputClient.of("localhost", SERVER_PORT);

      // when & then
      await()
          .atMost(Duration.ofSeconds(1))
          .until(
              () -> {
                client.tryToConnect();
                var registered =
                    underTest.selector().keys().stream()
                        .filter(k -> k.attachment() instanceof SeriputConnection)
                        .findFirst();
                if (registered.isPresent()) {
                  assertThat(registered.get().isValid()).isTrue();
                  assertThat(registered.get().interestOps()).isEqualTo(SelectionKey.OP_READ);
                  return true;
                }
                return false;
              });
      client.close();
    }

    @Test
    @SuppressWarnings("java:S1117")
    void should_RegisterConnectionsWithIoWorkersInRoundRobinOrder_When_MultiReactorMode()
        throws Exception {
      // given
      var allocator = new PooledByteBufferAllocator();
      try (var channel = ServerSocketChannel.open();
          var selector = Selector.open();
          var firstWorker = new SeriputIoWorker(0, allocator, requestHandler);
          var secondWorker = new SeriputIoWorker(1, allocator, requestHandler);
          var underTest =
              new SeriputServer(
                  allocator,
                  channel,
                  List.of(firstWorker, secondWorker),
                  0,
                  requestHandler,
                  selector,
                  SERVER_THREAD_FACTORY)) {
        underTest.start();
        int port = channel.socket().getLocalPort();

        // when
        try (var first = new Socket(getLoopbackAddress(), port);
            var second = new Socket(getLoopbackAddress(), port);
            var third = new Socket(getLoopbackAddress(), port);
            var fourth = new Socket(getLoopbackAddress(), port)) {
          // then
          await()
              .untilAsserted(
                  () -> {
                    assertThat(registeredClientPorts(firstWorker.selector()))
                        .containsExactlyInAnyOrder(first.getLocalPort(), third.getLocalPort());
                    assertThat(registeredClientPorts(secondWorker.selector()))
                        .containsExactlyInAnyOrder(second.getLocalPort(), fourth.getLocalPort());
                  });
        }
      }
    }
  }

  @Nested
  final class ReadingWriting {
    @Test
    void should_Read_FromSeriputConnection_When_SelectionKeyIsApplicable() throws IOException {
      // given
      underTest.start();
      var client = SeriputClient.of("localhost", SERVER_PORT);
      when(requestHandler.handle(any(), anyInt(), anyInt()))
          .thenReturn(responseSerializer.notFound());

      // when
      await().until(client::tryToConnect);
      var request = requestSerializer.serializeGet("user:1");
      var requestBytes = new byte[request.limit()];
      request.get(requestBytes);
      client.write(requestBytes);

      // then
      await()
          .atMost(Duration.ofSeconds(1))
          .untilAsserted(
              () ->
                  verify(requestHandler, times(1))
                      .handle(
                          argThat(
                              buffer ->
                                  Arrays.equals(
                                      buffer,
                                      0,
                                      requestBytes.length,
                                      requestBytes,
                                      0,
                                      requestBytes.length)),
                          eq(0),
                          eq(requestBytes.length)));
      client.close();
    }

    @Test
    void should_Write_IntoSeriputConnection_When_SelectionKeyIsApplicable() throws IOException {
      // given
      underTest.start();
      var client = SeriputClient.of("localhost", SERVER_PORT);
      when(requestHandler.handle(any(), anyInt(), anyInt()))
          .thenReturn(responseSerializer.notFound());

      // when
      await().until(client::tryToConnect);
      var requestBuffer = requestSerializer.serializeGet("user:1");
      var requestBytes = new byte[requestBuffer.limit()];
      requestBuffer.get(requestBytes);
      client.write(requestBytes);

      // then
      await()
          .atMost(Duration.ofSeconds(1))
          .until(
              () -> {
                var expectedBuffer = responseSerializer.notFound();
                byte[] expectedBytes = new byte[expectedBuffer.limit()];
                if (client.available() < expectedBytes.length) {
                  return false;
                }
                expectedBuffer.get(expectedBytes);

                var actualBuffer = client.read(expectedBytes.length);
                var actualBytes = new byte[actualBuffer.limit()];
                actualBuffer.get(actualBytes);
                assertThat(actualBytes).isEqualTo(expectedBytes);
                return true;
              });
      client.close();
    }
  }

  @Nested
  final class ConnectionLifecycle {
    @Test
    void should_RemoveClosedConnection_When_ClientDisconnects() throws IOException {
      // given
      underTest.start();
      var client = SeriputClient.of("localhost", SERVER_PORT);
      var connection = new AtomicReference<SeriputConnection>();
      await()
          .until(
              () -> {
                if (client.tryToConnect() && !underTest.connections().isEmpty()) {
                  var connections =
                      underTest.connections().values().stream().findFirst().orElseThrow();
                  connection.set(connections.stream().findFirst().orElseThrow());
                  return true;
                }
                return false;
              });

      // when
      client.close(); // Triggers TCP FIN from client side.

      // then
      await()
          .untilAsserted(
              () -> {
                assertThat(connection.get().state()).isEqualTo(SeriputConnection.State.CLOSED);
                assertThat(connection.get().connection().isOpen()).isFalse();
                assertThat(underTest.connections()).isEmpty();
              });
    }

    @Test
    void should_Unregister_SelectionKey_When_ConnectionIsClosed() throws IOException {
      // given
      underTest.start();
      var client = SeriputClient.of("localhost", SERVER_PORT);
      var serverSelector = underTest.selector();
      await()
          .until(
              () -> {
                if (client.tryToConnect()) {
                  return serverSelector.keys().stream()
                      .anyMatch(k -> k.attachment() instanceof SeriputConnection);
                }
                return false;
              });
      var selectionKey =
          serverSelector.keys().stream()
              .filter(k -> k.attachment() instanceof SeriputConnection)
              .findFirst()
              .orElseThrow();

      // when
      client.close();

      // then
      await()
          .untilAsserted(
              () -> {
                assertThat(selectionKey.isValid()).isFalse();
                assertThat(serverSelector.keys()).doesNotContain(selectionKey);
              });
    }

    @Test
    void should_KeepOtherConnectionsOpen_When_OneClientDisconnects() throws IOException {
      // given
      when(requestHandler.handle(any(), anyInt(), anyInt()))
          .thenAnswer(_ -> responseSerializer.notFound());
      underTest.start();
      var selector = underTest.selector();
      try (var first = new Socket(getLoopbackAddress(), SERVER_PORT);
          var second = new Socket(getLoopbackAddress(), SERVER_PORT);
          var third = new Socket(getLoopbackAddress(), SERVER_PORT)) {
        await().untilAsserted(() -> assertThat(registeredClientPorts(selector)).hasSize(3));

        // when
        second.close();

        // then
        await()
            .untilAsserted(
                () ->
                    assertThat(registeredClientPorts(selector))
                        .containsExactlyInAnyOrder(first.getLocalPort(), third.getLocalPort()));
        var expected = responseSerializer.notFound().array();
        for (var client : List.of(first, third)) {
          client.setSoTimeout(2000);
          client.getOutputStream().write(testGetRequestPayload);
          var actual = client.getInputStream().readNBytes(expected.length);
          assertThat(actual).isEqualTo(expected);
        }
      }
    }
  }

  @Nested
  final class ServerShutdown {
    @Test
    @SuppressWarnings("null")
    void should_Close_AllConnections_When_SingleReactorMode() throws Exception {
      // given
      underTest.start();
      var clients =
          IntStream.range(0, 3).mapToObj(_ -> SeriputClient.of("localhost", SERVER_PORT)).toList();
      await().until(() -> clients.stream().allMatch(SeriputClient::tryToConnect));
      var serverSelector = underTest.selector();
      await()
          .untilAsserted(
              () ->
                  assertThat(
                          serverSelector.keys().stream()
                              .filter(k -> k.attachment() instanceof SeriputConnection)
                              .count())
                      .isEqualTo(3));
      var selectionKeys = serverSelector.keys().stream().toList();

      // when
      underTest.close();
      underTest.awaitShutdown();

      // then
      assertThat(selectionKeys.stream().noneMatch(SelectionKey::isValid)).isTrue();
      for (var client : clients) {
        assertThat(client.read(Integer.MAX_VALUE).remaining()).isZero();
        client.close();
      }
    }

    @Test
    @SuppressWarnings("java:S1117")
    void should_Close_AllIoWorkers_When_MultiReactorMode() throws Exception {
      // given
      var allocator = new PooledByteBufferAllocator();
      try (var channel = ServerSocketChannel.open();
          var selector = Selector.open();
          var firstWorker = new SeriputIoWorker(0, allocator, requestHandler);
          var secondWorker = new SeriputIoWorker(1, allocator, requestHandler)) {
        var workers = List.of(firstWorker, secondWorker);
        try (var underTest =
            new SeriputServer(
                allocator, channel, workers, 0, requestHandler, selector, SERVER_THREAD_FACTORY)) {
          underTest.start();
          for (var worker : workers) {
            assertThat(worker.state()).isEqualTo(SeriputIoWorker.State.RUNNING);
          }

          // when
          underTest.close();

          // then
          for (var worker : workers) {
            assertThat(worker.state()).isEqualTo(SeriputIoWorker.State.CLOSED);
            assertThat(worker.workerThread().isAlive()).isFalse();
            assertThat(worker.selector().isOpen()).isFalse();
          }
        }
      }
    }

    @Test
    @SuppressWarnings("null")
    void should_CloseServerChannelAndSelector() throws Exception {
      // given
      underTest.start();
      var selector = underTest.selector();
      var channel =
          selector.keys().stream()
              .map(SelectionKey::channel)
              .filter(ServerSocketChannel.class::isInstance)
              .findFirst()
              .orElseThrow();

      // when
      underTest.close();

      // then
      assertThat(channel.isOpen()).isFalse();
      assertThat(selector.isOpen()).isFalse();
    }

    @Test
    void should_Terminate_EventLoop() throws Exception {
      // given
      underTest.start();

      // when
      underTest.close();

      // then
      await().atMost(Duration.ofMillis(500)).until(() -> !underTest.serverThread().isAlive());
    }

    @Test
    void should_Close_Idempotent() throws Exception {
      // given
      underTest.start();

      // when
      assertThatNoException().isThrownBy(() -> underTest.close());
      assertThatNoException().isThrownBy(() -> underTest.close());
      underTest.awaitShutdown();

      // then
      assertThat(underTest.state()).isEqualTo(SeriputServer.State.CLOSED);
    }
  }

  @SuppressWarnings("null")
  private static List<Integer> registeredClientPorts(Selector selector) {
    return selector.keys().stream()
        .map(SelectionKey::attachment)
        .filter(SeriputConnection.class::isInstance)
        .map(SeriputConnection.class::cast)
        .map(connection -> connection.client().port())
        .toList();
  }
}
