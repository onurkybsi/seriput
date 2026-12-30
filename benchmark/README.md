# GET and PUT benchmarks

This module measures GET and PUT throughput and latency against a Seriput server running at
`127.0.0.1:8080`.

The fixed workload uses 50 persistent connections, 100,000 warm-up requests, and 1,000,000 measured
requests for one hot key containing the JSON value `"x"`. The longer measurement window reduces
the influence of short-lived host scheduling and JVM pauses on latency percentiles.

GET seeds the key once before warm-up. PUT writes the same value on every request.

## Running

Start the server:

```bash
./gradlew :server:run
```

In another terminal, run either benchmark:

```bash
./gradlew :benchmark:runGetBenchmark
./gradlew :benchmark:runPutBenchmark
```

Each successful run prints a summary and appends a row to
`benchmark/get-benchmark-results.csv` or `benchmark/put-benchmark-results.csv`, respectively.

For comparisons, run the benchmark several times before and after a change and compare median
throughput and latency percentiles under the same machine and JDK conditions.
