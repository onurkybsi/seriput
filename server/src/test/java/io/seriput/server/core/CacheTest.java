package io.seriput.server.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

final class CacheTest {
  private static final Key KEY = new Key(KeyType.UTF8, "user:1".getBytes());
  private static final Cache underTest = new Cache();

  @BeforeEach
  void setUp() {
    underTest.delete(KEY.type(), KEY.bytes(), 0, KEY.length());
  }

  @Nested
  final class Get {
    @ParameterizedTest
    @CsvSource({"user:1, 0", "__user:1__, 2"})
    void should_Return_StoredValue(String frame, int offset) {
      // given
      byte[] buffer = frame.getBytes();
      Value value = new Value(ValueType.JSON_UTF8, "{\"name\":\"Alice\"}".getBytes());
      underTest.put(KEY, value);

      // when
      var actual = underTest.get(KEY.type(), buffer, offset, KEY.length());

      // then
      assertThat(actual).isEqualTo(value);
    }

    @Test
    void should_Return_Null_When_NoValueStoredByGivenKey() {
      // given
      byte[] buffer = KEY.bytes();

      // when
      var actual = underTest.get(KEY.type(), buffer, 0, buffer.length);

      // then
      assertThat(actual).isNull();
    }

    @Test
    void should_Throw_NPE_When_TypeIsNull() {
      // given
      byte[] buffer = KEY.bytes();

      // when & then
      assertThatThrownBy(() -> underTest.get(null, buffer, 0, buffer.length))
          .isInstanceOf(NullPointerException.class)
          .hasMessage("type may not be null!");
    }

    @Test
    void should_Throw_NPE_When_BufferIsNull() {
      // given
      KeyType type = KEY.type();

      // when & then
      assertThatThrownBy(() -> underTest.get(type, null, 0, 0))
          .isInstanceOf(NullPointerException.class)
          .hasMessage("buffer may not be null!");
    }
  }

  @Nested
  final class Put {
    @Test
    void should_Store_GivenKeyAndValue() {
      // given
      Value value = new Value(ValueType.JSON_UTF8, "{\"name\":\"Alice\",\"age\":30}".getBytes());

      // when
      underTest.put(KEY, value);

      // then
      var stored = underTest.get(KEY.type(), KEY.bytes(), 0, KEY.length());
      assertThat(stored).isEqualTo(value);
    }

    @Test
    void should_Replace_Value_When_DistinctKeysHaveSameTypeAndBytes() {
      // given
      underTest.put(KEY, new Value(ValueType.JSON_UTF8, "1".getBytes()));
      Key equivalent = new Key(KEY.type(), KEY.bytes().clone());
      Value replacement = new Value(ValueType.JSON_UTF8, "2".getBytes());

      // when
      underTest.put(equivalent, replacement);

      // then
      var actual = underTest.get(KEY.type(), KEY.bytes(), 0, KEY.length());
      assertThat(actual).isEqualTo(replacement);
    }

    @Test
    void should_Throw_NPE_When_GivenKeyIsNull() {
      // given
      Key key = null;
      Value value = new Value(ValueType.JSON_UTF8, "{\"name\":\"Alice\",\"age\":30}".getBytes());

      // when & then
      assertThatThrownBy(() -> underTest.put(key, value)).hasMessage("key may not be null!");
    }

    @Test
    void should_Throw_NPE_When_GivenValueIsNull() {
      // given
      Value value = null;

      // when & then
      assertThatThrownBy(() -> underTest.put(KEY, value)).hasMessage("value may not be null!");
    }
  }

  @Nested
  final class Delete {
    @ParameterizedTest
    @CsvSource({"user:1, 0", "__user:1__, 2"})
    void should_Delete_StoredValue(String frame, int offset) {
      // given
      byte[] buffer = frame.getBytes();
      Value value = new Value(ValueType.JSON_UTF8, "{\"name\":\"Alice\"}".getBytes());
      underTest.put(KEY, value);

      // when
      var actual = underTest.delete(KEY.type(), buffer, offset, KEY.length());

      // then
      assertThat(actual).isEqualTo(value);
      assertThat(underTest.get(KEY.type(), KEY.bytes(), 0, KEY.length())).isNull();
    }

    @Test
    void should_Return_Null_When_NoValueStoredByGivenKey() {
      // given
      byte[] buffer = KEY.bytes();

      // when
      var actual = underTest.delete(KEY.type(), buffer, 0, buffer.length);

      // then
      assertThat(actual).isNull();
    }

    @Test
    void should_Throw_NPE_When_TypeIsNull() {
      // given
      byte[] buffer = KEY.bytes();

      // when & then
      assertThatThrownBy(() -> underTest.delete(null, buffer, 0, buffer.length))
          .isInstanceOf(NullPointerException.class)
          .hasMessage("type may not be null!");
    }

    @Test
    void should_Throw_NPE_When_BufferIsNull() {
      // given
      KeyType type = KEY.type();

      // when & then
      assertThatThrownBy(() -> underTest.delete(type, null, 0, 0))
          .isInstanceOf(NullPointerException.class)
          .hasMessage("buffer may not be null!");
    }
  }
}
