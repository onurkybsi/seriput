package io.seriput.benchmark;

import java.nio.file.Path;
import java.time.Clock;

final class SeriputPutBenchmark {
  private static final Path RESULTS_FILE = Path.of("benchmark", "put-benchmark-results.csv");

  private SeriputPutBenchmark() {}

  public static void main() throws Exception {
    BenchmarkResult result = NioBenchmarkRunner.runPut(BenchmarkWorkload.DEFAULT);
    System.out.print(BenchmarkConsole.format("PUT", result)); // NOSONAR
    CsvResultWriter.append(RESULTS_FILE, result, Clock.systemUTC());
  }
}
