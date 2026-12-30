package io.seriput.benchmark;

import java.nio.file.Path;
import java.time.Clock;

final class SeriputDeleteBenchmark {
  private static final Path RESULTS_FILE = Path.of("benchmark", "delete-benchmark-results.csv");

  private SeriputDeleteBenchmark() {}

  public static void main() throws Exception {
    BenchmarkResult result = NioBenchmarkRunner.runDelete(BenchmarkWorkload.DEFAULT);
    System.out.print(BenchmarkConsole.format("DELETE", result)); // NOSONAR
    CsvResultWriter.append(RESULTS_FILE, result, Clock.systemUTC());
  }
}
