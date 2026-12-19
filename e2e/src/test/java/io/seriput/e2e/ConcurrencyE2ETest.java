package io.seriput.e2e;

import static java.util.UUID.randomUUID;
import static java.util.concurrent.CompletableFuture.allOf;
import static java.util.concurrent.CompletableFuture.supplyAsync;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;

import io.seriput.client.exception.NotFoundException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

final class ConcurrencyE2ETest extends AbstractE2ETest {
  private static final int REQUEST_COUNT = 32;

  @Nested
  final class Put {
    @Test
    void should_StoreDistinctValuesConcurrently() throws Exception {
      // given
      var prefix = randomUUID().toString();

      // when
      var writes =
          IntStream.range(0, REQUEST_COUNT)
              .mapToObj(
                  i ->
                      supplyAsync(() -> underTest.put(prefix + i, "value-" + i))
                          .thenCompose(future -> future))
              .toList();
      allOf(writes.toArray(CompletableFuture[]::new)).get(5, SECONDS);

      // then
      for (int i = 0; i < REQUEST_COUNT; i++) {
        var expected = "value-" + i;
        var actual = underTest.get(prefix + i, String.class).get(5, SECONDS);
        assertThat(actual).isEqualTo(expected);
      }
    }

    @Test
    void should_ExposeWritesToOtherClients() throws Exception {
      try (var reader = newClient(1)) {
        // given
        var key = randomUUID().toString();

        // when
        underTest.put(key, "stored value").get(5, SECONDS);

        // then
        var expected = "stored value";
        var actual = reader.get(key, String.class).get(5, SECONDS);
        assertThat(actual).isEqualTo(expected);
      }
    }
  }

  @Nested
  final class Get {
    @ParameterizedTest
    @ValueSource(ints = {1, 4})
    @SuppressWarnings("null")
    void should_ReturnCorrectValuesForConcurrentReads(int poolSize) throws Exception {
      try (var reader = newClient(poolSize)) {
        // given
        var prefix = randomUUID().toString();
        for (int i = 0; i < REQUEST_COUNT; i++) {
          underTest.put(prefix + i, "value-" + i).get(5, SECONDS);
        }

        // when
        var reads =
            IntStream.range(0, REQUEST_COUNT)
                .mapToObj(i -> reader.get(prefix + i, String.class))
                .toList();

        // then
        allOf(reads.toArray(CompletableFuture[]::new)).get(5, SECONDS);
        var actual = reads.stream().map(CompletableFuture::join).toList();
        var expected = IntStream.range(0, REQUEST_COUNT).mapToObj(i -> "value-" + i).toList();
        assertThat(actual).containsExactlyElementsOf(expected);
      }
    }

    @Test
    void should_KeepConnectionUsableAfterNotFoundResponse() throws Exception {
      try (var reader = newClient(1)) {
        // given
        var key = randomUUID().toString();
        var missingKey = randomUUID().toString();
        underTest.put(key, "stored value").get(5, SECONDS);

        // when
        var missing = reader.get(missingKey, String.class);
        var actual = reader.get(key, String.class);

        // then
        var expected = "stored value";
        assertThat(missing)
            .failsWithin(5, SECONDS)
            .withThrowableOfType(ExecutionException.class)
            .withCauseInstanceOf(NotFoundException.class);
        assertThat(actual.get(5, SECONDS)).isEqualTo(expected);
      }
    }
  }

  @Nested
  final class Delete {
    @Test
    void should_ExposeDeletesToOtherClients() throws Exception {
      try (var reader = newClient(1)) {
        // given
        var key = randomUUID().toString();
        reader.put(key, "stored value").get(5, SECONDS);

        // when
        underTest.delete(key).get(5, SECONDS);

        // then
        var actual = reader.get(key, String.class);
        assertThat(actual)
            .failsWithin(5, SECONDS)
            .withThrowableOfType(ExecutionException.class)
            .withCauseInstanceOf(NotFoundException.class);
      }
    }
  }
}
