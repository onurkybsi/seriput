package io.seriput.e2e;

import static java.util.UUID.randomUUID;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;

import io.seriput.client.exception.NotFoundException;
import java.util.concurrent.ExecutionException;
import org.junit.jupiter.api.Test;

final class DeleteE2ETest extends AbstractE2ETest {
  @Test
  void should_RemoveValue() throws Exception {
    // given
    var key = randomUUID().toString();
    underTest.put(key, "original").get(5, SECONDS);

    // when
    underTest.delete(key).get(5, SECONDS);

    // then
    var actual = underTest.get(key, String.class);
    assertThat(actual)
        .failsWithin(5, SECONDS)
        .withThrowableOfType(ExecutionException.class)
        .withCauseInstanceOf(NotFoundException.class);
  }

  @Test
  void should_PreserveOtherValues_When_DeletingKey() throws Exception {
    // given
    var key = randomUUID().toString();
    underTest.put(key, "original").get(5, SECONDS);
    var otherKey = randomUUID().toString();
    underTest.put(otherKey, "unchanged").get(5, SECONDS);

    // when
    underTest.delete(key).get(5, SECONDS);

    // then
    var expected = "unchanged";
    var actual = underTest.get(otherKey, String.class).get(5, SECONDS);
    assertThat(actual).isEqualTo(expected);
  }

  @Test
  void should_FailWithNotFoundException_When_KeyDoesNotExist() {
    // given
    var key = randomUUID().toString();

    // when
    var actual = underTest.delete(key);

    // then
    assertThat(actual)
        .failsWithin(5, SECONDS)
        .withThrowableOfType(ExecutionException.class)
        .withCauseInstanceOf(NotFoundException.class);
  }
}
