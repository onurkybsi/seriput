package io.seriput.benchmark;

import java.util.Locale;

final class BenchmarkConsole {
  private BenchmarkConsole() {}

  static String format(String operation, BenchmarkResult result) {
    LatencyStatistics latency = result.statistics();
    return String.format(
        Locale.ROOT,
        """
        ====== SERIPUT %s ======
          %d requests completed in %.3f seconds
          %d parallel clients
          %d bytes payload
          keep alive: 1
          throughput: %.3f requests per second
        Latency (ms):
          avg: %.3f
          min: %.3f
          p50: %.3f
          p95: %.3f
          p99: %.3f
          max: %.3f
        """,
        operation,
        result.requests(),
        result.elapsedSeconds(),
        result.connections(),
        result.payloadBytes(),
        result.rps(),
        latency.averageMs(),
        latency.minimumMs(),
        latency.p50Ms(),
        latency.p95Ms(),
        latency.p99Ms(),
        latency.maximumMs());
  }
}
