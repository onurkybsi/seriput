package io.seriput.e2e;

import static java.util.UUID.randomUUID;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;

import io.seriput.client.exception.NotFoundException;
import java.util.List;
import java.util.concurrent.ExecutionException;
import org.junit.jupiter.api.Test;

final class GetE2ETest extends AbstractE2ETest {
  @Test
  void should_ReturnStoredValue() throws Exception {
    // given
    var key = randomUUID().toString();
    underTest.put(key, "stored value").get(5, SECONDS);

    // when
    var actual = underTest.get(key, String.class).get(5, SECONDS);

    // then
    var expected = "stored value";
    assertThat(actual).isEqualTo(expected);
  }

  @Test
  void should_ReturnSameValue_When_ReadRepeatedly() throws Exception {
    // given
    var key = randomUUID().toString();
    underTest.put(key, "stored value").get(5, SECONDS);

    // when
    var actual =
        List.of(
            underTest.get(key, String.class).get(5, SECONDS),
            underTest.get(key, String.class).get(5, SECONDS));

    // then
    var expected = "stored value";
    assertThat(actual).containsExactly(expected, expected);
  }

  @Test
  void should_FailWithNotFoundException_When_KeyDoesNotExist() {
    // given
    var key = randomUUID().toString();

    // when
    var actual = underTest.get(key, String.class);

    // then
    assertThat(actual)
        .failsWithin(5, SECONDS)
        .withThrowableOfType(ExecutionException.class)
        .withCauseInstanceOf(NotFoundException.class);
  }
}
