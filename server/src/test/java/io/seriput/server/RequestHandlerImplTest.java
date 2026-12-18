package io.seriput.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.inOrder;

import io.seriput.common.HeapByteBufferAllocator;
import io.seriput.common.ObjectMapperProvider;
import io.seriput.server.core.Value;
import io.seriput.server.core.ValueType;
import io.seriput.server.fixture.RequestFixtures;
import io.seriput.server.serialization.response.ResponseSerializer;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

final class RequestHandlerImplTest {
  private static final ResponseSerializer responseSerializer =
      new ResponseSerializer(new HeapByteBufferAllocator());
  private static final RequestHandler underTest =
      new RequestHandlerImpl(responseSerializer, Collections.emptyList());

  @Nested
  final class Get {
    @ParameterizedTest
    @CsvSource({"get:full, 0", "get:slice, 2"})
    void should_Return_Ok_When_KeyExists(String key, int frameOffset) {
      // given
      String value = "{\"name\":\"Alice\",\"age\":30}";
      byte[] putRequest = RequestFixtures.serializePut(key, value);
      underTest.handle(putRequest, 0, putRequest.length);
      byte[] request = RequestFixtures.serializeGet(key);
      byte[] requestBuffer = frameBuffer(request, frameOffset);

      // when
      var actual = underTest.handle(requestBuffer, frameOffset, request.length);

      // then
      var expectedValue =
          new Value(
              ValueType.JSON_UTF8, ObjectMapperProvider.getInstance().writeValueAsBytes(value));
      var expected = responseSerializer.ok(expectedValue);
      assertThat(actual.array()).isEqualTo(expected.array());
    }

    @ParameterizedTest
    @CsvSource({"get:missing:full, 0", "get:missing:slice, 2"})
    void should_Return_NotFound_When_KeyIsMissing(String key, int frameOffset) {
      // given
      byte[] request = RequestFixtures.serializeGet(key);
      byte[] requestBuffer = frameBuffer(request, frameOffset);

      // when
      var actual = underTest.handle(requestBuffer, frameOffset, request.length);

      // then
      var expected = responseSerializer.notFound();
      assertThat(actual.array()).isEqualTo(expected.array());
    }
  }

  @Nested
  final class Put {
    @ParameterizedTest
    @CsvSource({"put:user:1, 0", "slice:user:1, 2"})
    void should_Store_KeyAndValueAnd_Return_Ok(String key, int frameOffset) {
      // given
      String value = "{\"name\":\"Alice\",\"age\":30}";
      byte[] request = RequestFixtures.serializePut(key, value);
      byte[] requestBuffer = frameBuffer(request, frameOffset);

      // when
      var actual = underTest.handle(requestBuffer, frameOffset, request.length);

      // then
      var expected = responseSerializer.ok();
      assertThat(actual.array()).isEqualTo(expected.array());
      byte[] getRequest = RequestFixtures.serializeGet(key);
      var stored = underTest.handle(getRequest, 0, getRequest.length);
      var expectedStoredValue =
          new Value(
              ValueType.JSON_UTF8, ObjectMapperProvider.getInstance().writeValueAsBytes(value));
      assertThat(stored.array()).isEqualTo(responseSerializer.ok(expectedStoredValue).array());
    }
  }

  @Nested
  final class Delete {
    @ParameterizedTest
    @CsvSource({"delete:full, 0", "delete:slice, 2"})
    void should_Return_Ok_When_KeyExists(String key, int frameOffset) {
      // given
      String value = "{\"name\":\"Alice\",\"age\":30}";
      byte[] putRequest = RequestFixtures.serializePut(key, value);
      underTest.handle(putRequest, 0, putRequest.length);
      byte[] request = RequestFixtures.serializeDelete(key);
      byte[] requestBuffer = frameBuffer(request, frameOffset);

      // when
      var actual = underTest.handle(requestBuffer, frameOffset, request.length);

      // then
      var expected = responseSerializer.ok();
      assertThat(actual.array()).isEqualTo(expected.array());
      byte[] getRequest = RequestFixtures.serializeGet(key);
      var deleted = underTest.handle(getRequest, 0, getRequest.length);
      var expectedDeleted = responseSerializer.notFound();
      assertThat(deleted.array()).isEqualTo(expectedDeleted.array());
    }

    @ParameterizedTest
    @CsvSource({"delete:missing:full, 0", "delete:missing:slice, 2"})
    void should_Return_NotFound_When_KeyIsMissing(String key, int frameOffset) {
      // given
      byte[] request = RequestFixtures.serializeDelete(key);
      byte[] requestBuffer = frameBuffer(request, frameOffset);

      // when
      var actual = underTest.handle(requestBuffer, frameOffset, request.length);

      // then
      var expected = responseSerializer.notFound();
      assertThat(actual.array()).isEqualTo(expected.array());
    }
  }

  @Nested
  @ExtendWith(MockitoExtension.class)
  final class Interception {
    @Mock private RequestInterceptor interceptor;

    @ParameterizedTest
    @CsvSource({"intercept:full, 0", "intercept:slice, 2"})
    void should_Pass_RequestFrameWithoutCopying(String key, int frameOffset) {
      // given
      byte[] request = RequestFixtures.serializeGet(key);
      byte[] requestBuffer = frameBuffer(request, frameOffset);
      var underTest = new RequestHandlerImpl(responseSerializer, List.of(interceptor)); // NOSONAR

      // when
      var actual = underTest.handle(requestBuffer, frameOffset, request.length);

      // then
      var order = inOrder(interceptor);
      order.verify(interceptor).before(same(requestBuffer), eq(frameOffset), eq(request.length));
      order
          .verify(interceptor)
          .after(
              same(requestBuffer),
              eq(frameOffset),
              eq(request.length),
              argThat(response -> response.isReadOnly() && response.equals(actual)));
    }
  }

  private static byte[] frameBuffer(byte[] buffer, int frameOffset) {
    if (frameOffset == 0) {
      return buffer;
    }
    byte[] frame = new byte[buffer.length + 2 * frameOffset];
    System.arraycopy(buffer, 0, frame, frameOffset, buffer.length);
    return frame;
  }
}
