# Geometry benchmark report

## Method

Native Rust release benchmark on Linux x86_64, AMD Ryzen 9 7845HX (12 cores,
24 threads), Rust 1.93.0 / LLVM 21.1.8. Command: `cargo bench --offline
--bench geometry_bench`. Each case uses prebuilt varying arrays, 100,000 warm-up
operations, and eleven samples of one million operations. Inputs and results
pass through `std::hint::black_box`. The table reports p10, median, p90, and
throughput from `results/geometry-benchmark-memory.log`; values are ns/op.

| Operation | p10 | Median | p90 | Median throughput |
|---|---:|---:|---:|---:|
| Point arithmetic | 0.61 | 0.65 | 0.67 | 1.55B ops/s |
| Rectangle overlap and clip | 4.18 | 4.26 | 4.29 | 234.7M ops/s |
| Rectangle union | 4.70 | 4.71 | 4.76 | 212.2M ops/s |
| Four-point bounds calculation | 5.13 | 5.15 | 5.20 | 194.1M ops/s |
| Transformed bounds | 14.94 | 14.99 | 15.15 | 66.7M ops/s |
| Matrix composition | 6.97 | 6.98 | 7.00 | 143.3M ops/s |

Sample dispersion was p90-p10 divided by median: about 10% for point arithmetic,
3% for intersection, 1% for union, 1% for bounds calculation, 1% for transformed
bounds, and less than 1% for matrix composition. Point arithmetic is especially sensitive
to timer resolution at sub-nanosecond measured cost; treat its throughput as a
microbenchmark estimate, not a product metric.

Measured peak resident memory was 3,204 KiB for the benchmark process. The
operation paths use fixed-size values and stack arrays; allocation-free claims
come from source inspection, not a counting allocator. Setup vectors are outside
timing. No Clojure comparison is included because this task does not have a
matched warm-up and workload for these operations. These results say nothing
about browser, renderer, or WASM bridge performance.

Raw output: `results/geometry-benchmark.log` and
`results/geometry-benchmark-memory.log`.
