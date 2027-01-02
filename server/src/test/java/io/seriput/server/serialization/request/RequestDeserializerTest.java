package io.seriput.server.serialization.request;

import static org.assertj.core.api.AssertionsForClassTypes.assertThat;
import static org.assertj.core.api.AssertionsForClassTypes.assertThatThrownBy;

import io.seriput.server.core.KeyType;
import io.seriput.server.core.ValueType;
import io.seriput.server.exception.ProtocolViolationException;
import java.nio.ByteBuffer;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

final class RequestDeserializerTest {
  @Nested
  final class Operation {
    @Test
    void should_Return_Operation_When_OperationIdIsValid() {
      // given
      byte[] buffer = {RequestOp.PUT.op()};

      // when
      RequestOp actual = RequestDeserializer.operation(buffer, 0);

      // then
      assertThat(actual).isEqualTo(RequestOp.PUT);
    }

    @Test
    void should_Throw_ProtocolViolationException_When_OperationIdIsUnknown() {
      // given
      byte[] buffer = {Byte.MAX_VALUE};

      // when & then
      assertThatThrownBy(() -> RequestDeserializer.operation(buffer, 0))
          .isInstanceOf(ProtocolViolationException.class)
          .hasMessage("Unknown request op: 127");
    }
  }

  @Nested
  final class KeyTypeTests {
    @Test
    void should_Return_KeyType_When_KeyTypeIdIsValid() {
      // given
      byte[] buffer = headersOnlyFrame(0, 0).array();

      // when
      KeyType actual = RequestDeserializer.keyType(buffer, 0);

      // then
      assertThat(actual).isEqualTo(KeyType.UTF8);
    }

    @Test
    void should_Throw_ProtocolViolationException_When_KeyTypeIdIsUnknown() {
      // given
      byte[] buffer = headersOnlyFrame(0, 0).put(1, Byte.MAX_VALUE).array();

      // when & then
      assertThatThrownBy(() -> RequestDeserializer.keyType(buffer, 0))
          .isInstanceOf(ProtocolViolationException.class)
          .hasMessage("Unknown key type: 127");
    }
  }

  @Nested
  final class KeyLengthTests {
    @Test
    void should_Return_KeyLength() {
      // given
      ByteBuffer buffer = headersOnlyFrame(42, 0);

      // when
      int actual = RequestDeserializer.keyLength(buffer.array(), 0);

      // then
      assertThat(actual).isEqualTo(42);
    }
  }

  @Nested
  final class ValueTypeTests {
    @Test
    void should_Return_ValueType_When_ValueTypeIdIsValid() {
      // given
      byte[] buffer = headersOnlyFrame(0, 0).array();

      // when
      ValueType actual = RequestDeserializer.valueType(buffer, 0);

      // then
      assertThat(actual).isEqualTo(ValueType.JSON_UTF8);
    }

    @Test
    void should_Throw_ProtocolViolationException_When_ValueTypeIdIsUnknown() {
      // given
      byte[] buffer = headersOnlyFrame(0, 0).put(2, Byte.MAX_VALUE).array();

      // when & then
      assertThatThrownBy(() -> RequestDeserializer.valueType(buffer, 0))
          .isInstanceOf(ProtocolViolationException.class)
          .hasMessage("Unknown value type: 127");
    }
  }

  @Nested
  final class ValueLengthTests {
    @Test
    void should_Return_ValueLength() {
      // given
      ByteBuffer buffer = headersOnlyFrame(0, 42);

      // when
      int actual = RequestDeserializer.valueLength(buffer.array(), 0);

      // then
      assertThat(actual).isEqualTo(42);
    }
  }

  @Nested
  final class FrameSize {
    @Test
    void should_Return_FrameSize_When_HeaderLengthsAreValid() {
      // given
      ByteBuffer buffer = headersOnlyFrame(3, 5);

      // when
      int actual = RequestDeserializer.frameSize(buffer, 32);

      // then
      int expected = RequestDeserializer.headerSize() + 8;
      assertThat(actual).isEqualTo(expected);
    }

    @Test
    void should_Throw_ProtocolViolationException_When_KeyLengthIsNegative() {
      // given
      ByteBuffer buffer = headersOnlyFrame(-1, 0);

      // when & then
      assertThatThrownBy(() -> RequestDeserializer.frameSize(buffer, 32))
          .isInstanceOf(ProtocolViolationException.class)
          .hasMessage("Negative key length: -1");
    }

    @Test
    void should_Throw_ProtocolViolationException_When_ValueLengthIsNegative() {
      // given
      ByteBuffer buffer = headersOnlyFrame(0, -1);

      // when & then
      assertThatThrownBy(() -> RequestDeserializer.frameSize(buffer, 32))
          .isInstanceOf(ProtocolViolationException.class)
          .hasMessage("Negative value length: -1");
    }

    @Test
    void should_Throw_ProtocolViolationException_When_FrameSizeExceedsMaximum() {
      // given
      ByteBuffer buffer = headersOnlyFrame(Integer.MAX_VALUE, Integer.MAX_VALUE);

      // when & then
      assertThatThrownBy(() -> RequestDeserializer.frameSize(buffer, 8192))
          .isInstanceOf(ProtocolViolationException.class)
          .hasMessage("Frame size exceeds maximum: 4294967305 > 8192");
    }
  }

  private static ByteBuffer headersOnlyFrame(int keyLength, int valueLength) {
    ByteBuffer buffer = ByteBuffer.allocate(RequestDeserializer.headerSize());
    buffer.put(RequestOp.PUT.op());
    buffer.put(KeyType.UTF8.typeId());
    buffer.put(ValueType.JSON_UTF8.typeId());
    buffer.putInt(keyLength);
    buffer.putInt(valueLength);
    return buffer.flip(); // Switch to read mode
  }
}
