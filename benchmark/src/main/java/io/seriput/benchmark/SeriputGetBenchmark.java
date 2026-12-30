package io.seriput.benchmark;

import java.nio.file.Path;
import java.time.Clock;

final class SeriputGetBenchmark {
  private static final Path RESULTS_FILE = Path.of("benchmark", "get-benchmark-results.csv");

  private SeriputGetBenchmark() {}

  public static void main() throws Exception {
    BenchmarkResult result = NioBenchmarkRunner.runGet(BenchmarkWorkload.DEFAULT);
    System.out.print(BenchmarkConsole.format("GET", result)); // NOSONAR
    CsvResultWriter.append(RESULTS_FILE, result, Clock.systemUTC());
  }
}
