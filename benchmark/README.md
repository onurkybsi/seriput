# GET, PUT, and DELETE benchmarks

This module measures GET, PUT, and DELETE throughput and latency against a Seriput server running at
`127.0.0.1:8080`.

The fixed workload uses 50 persistent connections, 100,000 warm-up requests, and 1,000,000 measured
requests per benchmark. The longer measurement window reduces
the influence of short-lived host scheduling and JVM pauses on latency percentiles.

GET and PUT use one hot key with the JSON value `"x"`. GET seeds the key once before warm-up.
PUT writes the same value on every request.

DELETE first writes 1,100,000 distinct keys with the prefix `seriput-benchmark-key-delete-`.
Each warm-up and measured DELETE removes one existing key and must succeed. Setup writes and
request serialization are excluded from the measurements. Use a dedicated server with enough
memory for the seeded keys.

## Running

Start the server:

```bash
./gradlew :server:run
```

In another terminal, run one benchmark at a time:

```bash
./gradlew :benchmark:runGetBenchmark
./gradlew :benchmark:runPutBenchmark
./gradlew :benchmark:runDeleteBenchmark
```

Each successful run prints a summary and appends a row to the corresponding file in `benchmark/`
(`get-benchmark-results.csv`, `put-benchmark-results.csv`, or `delete-benchmark-results.csv`).

For comparisons, run the benchmark several times before and after a change and compare median
throughput and latency percentiles under the same machine and JDK conditions.
