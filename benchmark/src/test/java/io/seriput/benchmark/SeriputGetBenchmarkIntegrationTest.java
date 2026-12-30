package io.seriput.benchmark;

import static org.assertj.core.api.Assertions.assertThat;

import io.seriput.server.SeriputServer;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

final class SeriputGetBenchmarkIntegrationTest {
  @ParameterizedTest
  @ValueSource(ints = {10, 1, 0})
  void should_CompleteReducedWorkload_When_RealServerIsRunning(int warmupRequests)
      throws Exception {
    // given
    int port = availablePort();
    var workload =
        new BenchmarkWorkload(
            "127.0.0.1",
            port,
            2,
            warmupRequests,
            20,
            Duration.ofSeconds(2),
            "seriput-benchmark-integration-key",
            "\"x\"".getBytes(StandardCharsets.UTF_8));
    var underTest = new NioGetBenchmarkRunner();

    // when
    BenchmarkResult actual;
    try (var server = SeriputServer.builder(port).build()) {
      server.start();
      actual = underTest.run(workload);
    }

    // then
    assertThat(actual.completedRequests()).isEqualTo(20);
    assertThat(actual.connections()).isEqualTo(2);
    assertThat(actual.latency().minimumMs()).isGreaterThanOrEqualTo(0.001);
  }

  private static int availablePort() throws Exception {
    try (var socket = new ServerSocket(0)) {
      return socket.getLocalPort();
    }
  }
}
