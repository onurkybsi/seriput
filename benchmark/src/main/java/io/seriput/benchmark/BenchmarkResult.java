package io.seriput.benchmark;

import org.HdrHistogram.Histogram;

record BenchmarkResult(
    int connections,
    int responsePayloadBytes,
    long requests,
    double elapsedSeconds,
    double rps,
    LatencyStatistics statistics) {
  static BenchmarkResult from(BenchmarkWorkload workload, long elapsedNanos, Histogram histogram) {
    double elapsedSeconds = elapsedNanos / 1_000_000_000.0;
    return new BenchmarkResult(
        workload.connections(),
        workload.payload().length,
        histogram.getTotalCount(),
        elapsedSeconds,
        histogram.getTotalCount() / elapsedSeconds,
        LatencyStatistics.from(histogram));
  }
}
