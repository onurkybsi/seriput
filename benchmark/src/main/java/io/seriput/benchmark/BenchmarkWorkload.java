package io.seriput.benchmark;

import io.seriput.common.ObjectMapperProvider;
import java.time.Duration;

record BenchmarkWorkload(
    String host,
    int port,
    int connections,
    int warmupRequests,
    int measuredRequests,
    Duration socketTimeout,
    String key,
    String value) {
  static final BenchmarkWorkload DEFAULT =
      new BenchmarkWorkload(
          "127.0.0.1",
          8080,
          50,
          100_000,
          1_000_000,
          Duration.ofSeconds(10),
          "seriput-benchmark-key",
          "x");

  BenchmarkWorkload {
    if (connections <= 0 || warmupRequests < 0 || measuredRequests <= 0) {
      throw new IllegalArgumentException("Request and connection count must be greater than zero!");
    }
  }

  byte[] valueBytes() {
    return ObjectMapperProvider.getInstance().writeValueAsBytes(value);
  }
}
