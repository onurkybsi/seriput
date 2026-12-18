package io.seriput.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;

import java.io.IOException;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
final class SeriputServerBuilderTest {
  @Mock private ServerSocketChannel channel;

  @Test
  void should_BuildServer_When_ConfigurationIsValid() throws Exception {
    // given
    var underTest = SeriputServer.builder(0).ioWorkerCount(1);

    // when
    var actual = underTest.build();

    // then
    try (actual) {
      actual.start();
      assertThat(actual.state()).isEqualTo(SeriputServer.State.RUNNING);
    }
  }

  @Test
  void should_CloseAllCloseableResources_When_IOExceptionIsThrown(
      @Mock MockedStatic<ServerSocketChannel> channels, @Mock MockedStatic<Selector> selectors)
      throws Exception {
    // given
    var underTest = SeriputServer.builder(0);
    var failure = new IOException();
    channels.when(ServerSocketChannel::open).thenReturn(channel);
    selectors.when(Selector::open).thenThrow(failure);

    // when
    var actual = catchThrowable(underTest::build);

    // then
    assertThat(actual).isSameAs(failure);
    verify(channel).close();
  }

  @Test
  void should_CloseAllCloseableResources_When_RuntimeExceptionIsThrown(
      @Mock MockedStatic<ServerSocketChannel> channels,
      @Mock MockedStatic<Selector> selectors,
      @Mock Selector selector)
      throws Exception {
    // given
    var underTest = SeriputServer.builder(0).ioWorkerCount(2);
    var failure = new IllegalStateException();
    channels.when(ServerSocketChannel::open).thenReturn(channel);
    selectors.when(Selector::open).thenReturn(selector).thenThrow(failure);

    // when
    var actual = catchThrowable(underTest::build);

    // then
    assertThat(actual).isSameAs(failure);
    var order = inOrder(selector, channel);
    order.verify(selector).close();
    order.verify(channel).close();
  }

  @Test
  void should_CloseAllCloseableResources_When_SecondIoWorkerThrowsIOException(
      @Mock MockedStatic<ServerSocketChannel> channels,
      @Mock MockedStatic<Selector> selectors,
      @Mock Selector selector,
      @Mock Selector firstWorkerSelector)
      throws Exception {
    // given
    var underTest = SeriputServer.builder(0).ioWorkerCount(2);
    var failure = new IOException();
    channels.when(ServerSocketChannel::open).thenReturn(channel);
    selectors.when(Selector::open).thenReturn(selector, firstWorkerSelector).thenThrow(failure);

    // when
    var actual = catchThrowable(underTest::build);

    // then
    assertThat(actual).isSameAs(failure);
    var order = inOrder(firstWorkerSelector, selector, channel);
    order.verify(firstWorkerSelector).close();
    order.verify(selector).close();
    order.verify(channel).close();
  }

  @Test
  void should_ThrowIllegalArgumentException_When_PortIsOutsideValidRange() {
    // given
    int port = 65_536;

    // when & then
    assertThatThrownBy(() -> SeriputServer.builder(port))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("'port' must be between 0 and 65535!");
  }

  @Test
  void should_ThrowIllegalArgumentException_When_IoWorkerCountIsNotPositive() {
    // given
    var underTest = SeriputServer.builder(8080);

    // when & then
    assertThatThrownBy(() -> underTest.ioWorkerCount(0))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("'ioWorkerCount' must be greater than zero!");
  }
}
