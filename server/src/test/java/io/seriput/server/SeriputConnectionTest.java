package io.seriput.server;

import static io.seriput.server.fixture.RequestFixtures.testGetRequestPayload;
import static io.seriput.server.fixture.RequestFixtures.testPutRequestPayload;
import static java.net.StandardSocketOptions.SO_SNDBUF;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.seriput.common.PooledByteBufferAllocator;
import io.seriput.server.serialization.response.ResponseSerializer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.util.Arrays;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

final class SeriputConnectionTest {
  private static final PooledByteBufferAllocator ALLOCATOR = new PooledByteBufferAllocator();
  private static final SeriputClient CLIENT;
  private static final ResponseSerializer RESPONSE_SERIALIZER = new ResponseSerializer(ALLOCATOR);

  static {
    try {
      CLIENT = new SeriputClient(InetAddress.getByName("localhost"), 6070);
    } catch (IOException exception) {
      throw new IllegalStateException(exception);
    }
  }

  // Client side connection. Send request to the worker through this.
  private SocketChannel clientConnection;
  // Server side connection.
  private SocketChannel serverConnection;
  private Selector selector;
  // The selection key of the server side connection.
  private SelectionKey selectionKey;
  // Fake SeriputServer.
  private ServerSocketChannel server;

  @BeforeEach
  void setUp() throws IOException {
    this.server = ServerSocketChannel.open();
    this.server.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
    this.clientConnection = SocketChannel.open(this.server.getLocalAddress());
    this.serverConnection = this.server.accept();
    this.serverConnection.configureBlocking(false);
    this.selector = Selector.open();
    this.selectionKey = this.serverConnection.register(this.selector, SelectionKey.OP_READ);
  }

  @AfterEach
  void cleanUp() throws IOException {
    this.clientConnection.close();
    this.serverConnection.close();
    this.selector.close();
    this.server.close();
  }

  @Nested
  @ExtendWith(MockitoExtension.class)
  final class Read {
    @Test
    void should_HandleRequest_When_RequestFrameArrivesAtOnce() throws IOException {
      // given
      var requestHandler = mock(RequestHandler.class);
      when(requestHandler.handle(any(), anyInt(), anyInt())).thenReturn(RESPONSE_SERIALIZER.ok());
      var underTest = createConnection(serverConnection, requestHandler);
      clientConnection.write(ByteBuffer.wrap(testPutRequestPayload));

      // when
      readWhenReady(underTest);

      // then
      verify(requestHandler, times(1)).handle(any(), eq(0), eq(testPutRequestPayload.length));
      // TODO: Verify also that the acquired response buffer is released. Same for other tests.
    }

    @ParameterizedTest
    @ValueSource(ints = {5, 7})
    void should_HandleRequest_When_RequestFrameArrivesInParts(int firstPartLength)
        throws IOException {
      // given
      var requestHandler = mock(RequestHandler.class);
      when(requestHandler.handle(any(), anyInt(), anyInt())).thenReturn(RESPONSE_SERIALIZER.ok());
      var underTest = createConnection(serverConnection, requestHandler);
      byte[] firstPart = Arrays.copyOfRange(testPutRequestPayload, 0, firstPartLength);
      byte[] secondPart =
          Arrays.copyOfRange(testPutRequestPayload, firstPartLength, testPutRequestPayload.length);

      // when
      clientConnection.write(ByteBuffer.wrap(firstPart));
      readWhenReady(underTest);
      clientConnection.write(ByteBuffer.wrap(secondPart));
      readWhenReady(underTest);

      // then
      var requestCaptor = ArgumentCaptor.forClass(byte[].class);
      verify(requestHandler, times(1))
          .handle(requestCaptor.capture(), eq(0), eq(testPutRequestPayload.length));
      assertThat(Arrays.copyOf(requestCaptor.getValue(), testPutRequestPayload.length))
          .isEqualTo(testPutRequestPayload);
    }

    @Test
    void should_CloseAndReleaseQueuedResponse_When_ClientClosesConnection(
        @Mock PooledByteBufferAllocator allocator, @Mock RequestHandler requestHandler)
        throws IOException {
      // given
      var underTest =
          new SeriputConnection(allocator, CLIENT, serverConnection, requestHandler, selectionKey);
      var response = ByteBuffer.allocate(1);
      underTest.outbound().add(response);
      clientConnection.close();

      // when
      readWhenReady(underTest);

      // then
      assertThat(underTest.state()).isEqualTo(SeriputConnection.State.CLOSED);
      assertThat(selectionKey.isValid()).isFalse();
      assertThat(serverConnection.isOpen()).isFalse();
      assertThat(underTest.outbound()).isEmpty();
      verify(allocator).release(same(response));
    }

    @Test
    void should_NotHandleRequest_When_NoBytesAreAvailable() {
      // given
      var requestHandler = mock(RequestHandler.class);
      var underTest = createConnection(serverConnection, requestHandler);

      // when
      underTest.read();

      // then
      verifyNoInteractions(requestHandler);
      assertThat(underTest.state()).isEqualTo(SeriputConnection.State.OPEN);
    }

    @Test
    void should_NotHandleRequest_When_RequestFrameIsNotComplete(@Mock RequestHandler requestHandler)
        throws IOException {
      // given
      var underTest = createConnection(serverConnection, requestHandler);
      clientConnection.write(
          ByteBuffer.wrap(testPutRequestPayload, 0, testPutRequestPayload.length - 1));

      // when
      readWhenReady(underTest);

      // then
      verifyNoInteractions(requestHandler);
      assertThat(underTest.state()).isEqualTo(SeriputConnection.State.OPEN);
    }

    @Test
    void should_EnqueueResponseAndSetWriteInterest_When_OutboundQueueIsNotEmpty(
        @Mock PooledByteBufferAllocator allocator, @Mock RequestHandler requestHandler)
        throws IOException {
      // given
      serverConnection.setOption(SO_SNDBUF, 4096); // 4 KB
      // 1 MB, so it cannot be written at once to the 4 KB socket buffer.
      var firstResponse = ByteBuffer.allocate(1024 * 1024);
      var secondResponse = ByteBuffer.allocate(1);
      when(requestHandler.handle(any(), anyInt(), anyInt()))
          .thenReturn(firstResponse, secondResponse);
      var underTest =
          new SeriputConnection(allocator, CLIENT, serverConnection, requestHandler, selectionKey);
      clientConnection.write(ByteBuffer.wrap(testGetRequestPayload));
      // Some bytes of the first response are written to the socket buffer, but not all.
      readWhenReady(underTest);
      assertThat(underTest.outbound()).containsExactly(firstResponse);
      // Clear the first response's write interest so the second must enable it again.
      selectionKey.interestOps(SelectionKey.OP_READ);
      clientConnection.write(ByteBuffer.wrap(testGetRequestPayload));

      // when
      readWhenReady(underTest);

      // then
      assertThat(underTest.outbound()).containsExactly(firstResponse, secondResponse);
      assertThat(selectionKey.interestOps())
          .isEqualTo(SelectionKey.OP_READ | SelectionKey.OP_WRITE);
      assertThat(secondResponse.position()).isZero();
      verifyNoInteractions(allocator);
    }

    @Test
    void should_Close_When_ExceptionIsThrown(@Mock RequestHandler requestHandler)
        throws IOException {
      // given
      var underTest = createConnection(serverConnection, requestHandler);
      when(requestHandler.handle(any(), anyInt(), anyInt()))
          .thenThrow(new RuntimeException("Test exception"));
      clientConnection.write(ByteBuffer.wrap(testGetRequestPayload));

      // when
      readWhenReady(underTest);

      // then
      assertThat(underTest.state()).isEqualTo(SeriputConnection.State.CLOSED);
    }

    @Test
    void should_Close_When_ReleasingWrittenResponseFails(
        @Mock PooledByteBufferAllocator allocator, @Mock RequestHandler requestHandler)
        throws IOException {
      // given
      var response = ByteBuffer.allocate(1);
      when(requestHandler.handle(any(), anyInt(), anyInt())).thenReturn(response);
      doThrow(new RuntimeException("Test exception")).when(allocator).release(any());
      clientConnection.write(ByteBuffer.wrap(testGetRequestPayload));
      var underTest =
          new SeriputConnection(allocator, CLIENT, serverConnection, requestHandler, selectionKey);

      // when
      readWhenReady(underTest);

      // then
      assertThat(underTest.state()).isEqualTo(SeriputConnection.State.CLOSED);
      verify(allocator).release(same(response));
    }
  }

  @Nested
  @ExtendWith(MockitoExtension.class)
  final class Write {
    @Mock private PooledByteBufferAllocator allocator;
    @Mock private RequestHandler requestHandler;
    private SeriputConnection underTest;

    @BeforeEach
    void setUp() {
      selectionKey.interestOps(SelectionKey.OP_READ | SelectionKey.OP_WRITE);
      underTest =
          new SeriputConnection(allocator, CLIENT, serverConnection, requestHandler, selectionKey);
    }

    @Test
    void should_WriteAndReleaseQueuedResponsesInOrder() throws IOException {
      // given
      var first = ByteBuffer.wrap(new byte[] {1});
      var second = ByteBuffer.wrap(new byte[] {2});
      underTest.outbound().add(first);
      underTest.outbound().add(second);

      // when
      underTest.write();

      // then
      var actual = clientConnection.socket().getInputStream().readNBytes(2);
      assertThat(actual).containsExactly(1, 2);
      var order = inOrder(allocator);
      order.verify(allocator).release(same(first));
      order.verify(allocator).release(same(second));
    }

    @Test
    void should_ClearWriteInterest_When_OutboundQueueIsDrained() {
      // given
      underTest.outbound().add(ByteBuffer.allocate(1));

      // when
      underTest.write();

      // then
      assertThat(underTest.outbound()).isEmpty();
      assertThat(selectionKey.interestOps()).isEqualTo(SelectionKey.OP_READ);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    void should_KeepResponseQueuedAndRetainWriteInterest_When_ResponseIsNotFullyWritten(
        int bytesWritten, @Mock SocketChannel channel) throws IOException {
      // given
      underTest = new SeriputConnection(allocator, CLIENT, channel, requestHandler, selectionKey);
      var response = ByteBuffer.allocate(2);
      underTest.outbound().add(response);
      when(channel.write(any(ByteBuffer.class)))
          .thenAnswer(
              invocation -> {
                ByteBuffer source = invocation.getArgument(0);
                source.position(source.position() + bytesWritten);
                return bytesWritten;
              });

      // when
      underTest.write();

      // then
      verify(channel).write(same(response));
      assertThat(underTest.outbound().peek()).isSameAs(response);
      assertThat(response.position()).isEqualTo(bytesWritten);
      assertThat(selectionKey.interestOps())
          .isEqualTo(SelectionKey.OP_READ | SelectionKey.OP_WRITE);
      verifyNoInteractions(allocator);
    }

    @Test
    void should_Close_When_ConnectionIsClosed() throws IOException {
      // given
      underTest.outbound().add(ByteBuffer.allocate(1));
      serverConnection.close();

      // when
      underTest.write();

      // then
      assertThat(underTest.state()).isEqualTo(SeriputConnection.State.CLOSED);
    }

    @Test
    void should_Close_When_RuntimeExceptionIsThrown() {
      // given
      var response = ByteBuffer.allocate(1);
      underTest.outbound().add(response);
      doThrow(new RuntimeException()).when(allocator).release(any());

      // when
      underTest.write();

      // then
      verify(allocator).release(same(response));
      assertThat(underTest.state()).isEqualTo(SeriputConnection.State.CLOSED);
    }
  }

  @Nested
  @ExtendWith(MockitoExtension.class)
  final class Close {
    @Mock private RequestHandler requestHandler;

    @Test
    void should_SetClosedAndCancelSelectionKeyAndCloseChannel() {
      // given
      var underTest = createConnection(serverConnection, requestHandler);

      // when
      underTest.close();

      // then
      assertThat(underTest.state()).isEqualTo(SeriputConnection.State.CLOSED);
      assertThat(selectionKey.isValid()).isFalse();
      assertThat(serverConnection.isOpen()).isFalse();
    }

    @Test
    void should_ReleaseAllQueuedResponses_When_OutboundQueueIsNotEmpty(
        @Mock PooledByteBufferAllocator allocator) {
      // given
      var underTest =
          new SeriputConnection(allocator, CLIENT, serverConnection, requestHandler, selectionKey);
      var first = ByteBuffer.allocate(1);
      var second = ByteBuffer.allocate(1);
      underTest.outbound().add(first);
      underTest.outbound().add(second);

      // when
      underTest.close();

      // then
      verify(allocator).release(same(first));
      verify(allocator).release(same(second));
      assertThat(underTest.outbound()).isEmpty();
    }

    @Test
    void should_DoNothing_When_ConnectionIsAlreadyClosed(
        @Mock SocketChannel channel, @Mock SelectionKey key) {
      // given
      var underTest = new SeriputConnection(ALLOCATOR, CLIENT, channel, requestHandler, key);
      underTest.close();
      clearInvocations(key, channel);

      // when
      underTest.close();

      // then
      verifyNoInteractions(key, channel);
      assertThat(underTest.state()).isEqualTo(SeriputConnection.State.CLOSED);
    }
  }

  private SeriputConnection createConnection(SocketChannel channel, RequestHandler requestHandler) {
    return new SeriputConnection(ALLOCATOR, CLIENT, channel, requestHandler, selectionKey);
  }

  private void readWhenReady(SeriputConnection underTest) throws IOException {
    int selected = this.selector.select(_ -> underTest.read(), 1_000);
    assertThat(selected).as("Readable connection within one second").isOne();
  }
}
