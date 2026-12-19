package io.seriput.e2e;

import static java.util.UUID.randomUUID;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

final class PutE2ETest extends AbstractE2ETest {
  @Test
  void should_StoreValue() throws Exception {
    // given
    var key = randomUUID().toString();

    // when
    underTest.put(key, "stored value").get(5, SECONDS);

    // then
    var expected = "stored value";
    var actual = underTest.get(key, String.class).get(5, SECONDS);
    assertThat(actual).isEqualTo(expected);
  }

  @Test
  void should_OverwriteValue_When_KeyAlreadyExists() throws Exception {
    // given
    var key = randomUUID().toString();
    underTest.put(key, "original").get(5, SECONDS);

    // when
    underTest.put(key, "replacement").get(5, SECONDS);

    // then
    var expected = "replacement";
    var actual = underTest.get(key, String.class).get(5, SECONDS);
    assertThat(actual).isEqualTo(expected);
  }

  @Test
  void should_PreserveOtherValues_When_OverwritingKey() throws Exception {
    // given
    var key = randomUUID().toString();
    underTest.put(key, "original").get(5, SECONDS);
    var otherKey = randomUUID().toString();
    underTest.put(otherKey, "unchanged").get(5, SECONDS);

    // when
    underTest.put(key, "replacement").get(5, SECONDS);

    // then
    var expected = "unchanged";
    var actual = underTest.get(otherKey, String.class).get(5, SECONDS);
    assertThat(actual).isEqualTo(expected);
  }

  @Test
  void should_StoreValue_When_KeyWasPreviouslyDeleted() throws Exception {
    // given
    var key = randomUUID().toString();
    underTest.put(key, "original").get(5, SECONDS);
    underTest.delete(key).get(5, SECONDS);

    // when
    underTest.put(key, "new value").get(5, SECONDS);

    // then
    var expected = "new value";
    var actual = underTest.get(key, String.class).get(5, SECONDS);
    assertThat(actual).isEqualTo(expected);
  }
}
