package io.seriput.benchmark;

import org.HdrHistogram.Histogram;

record BenchmarkResult(
    int connections,
    int valueBytes,
    long requests,
    double elapsedSeconds,
    double rps,
    LatencyStatistics statistics) {
  static BenchmarkResult from(
      BenchmarkWorkload workload, int valueBytes, long elapsedNanos, Histogram histogram) {
    double elapsedSeconds = elapsedNanos / 1_000_000_000.0;
    return new BenchmarkResult(
        workload.connections(),
        valueBytes,
        histogram.getTotalCount(),
        elapsedSeconds,
        histogram.getTotalCount() / elapsedSeconds,
        LatencyStatistics.from(histogram));
  }
}
