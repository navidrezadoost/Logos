# Matrix benchmark report

## Method

Benchmarks ran on Linux 6.12.112-1-MANJARO x86_64 with AMD Ryzen 9 7845HX, 24 logical CPUs, Rust 1.93.0 and Clojure CLI 1.12.5.1664. Rust used `cargo bench --offline`, release optimization, 50,000 warm-up operations, then nine timed samples. Clojure used the JVM, one million warm-up operations for each function, then seven timed samples. Each sample ran one million calls, except 100,000 calls for 16-operation repeated composition. The report gives median time/op, the slowest sample as a tail summary, and calculated throughput.

Peak resident memory is a sampled Linux `/proc/<pid>/status` `VmHWM` for the benchmark process. It includes runtime startup and benchmark harness memory. The Rust core uses only value types; source inspection confirms zero heap allocation in each operation. The benchmark does not install an allocation-counting allocator. Clojure constructs a new matrix or point record for the tested operation; its allocation count was not instrumented.

## Results

| Operation | Rust median ns/op | Rust slowest sample | Rust ops/s | Clojure median ns/op | Clojure slowest sample | Clojure ops/s |
|---|---:|---:|---:|---:|---:|---:|
| General multiply | 9.59 | 10.24 ms / 1M | 104.2M | 26.02 | 47.31 ms / 1M | 38.4M |
| Identity multiply | 9.80 | 9.89 ms / 1M | 102.1M | 26.60 | 29.32 ms / 1M | 37.6M |
| 16-step composition | 33.39 per chain | 3.96 ms / 100K | 29.9M chains/s | 294.58 per chain | 49.14 ms / 100K | 3.39M chains/s |
| Point transform | 6.60 | 6.82 ms / 1M | 151.6M | 67.92 | 71.70 ms / 1M | 14.7M |

Sampled peak RSS was 2,328 KiB for the Rust benchmark and 1,135,676 KiB for the Clojure/JVM process. The Clojure result varied between runs, especially for repeated composition, which shows JIT and runtime effects. These figures are native function measurements under separate runtimes; they do not establish an apples-to-apples speedup. They exclude Rust/WASM bridge, serialization, and application costs.

No target performance was set. Memory sampling was done at process level, and Clojure allocations were not counted. Raw successful output is in `results/rust-benchmark-memory-summary.log` and `results/clojure-benchmark-memory-summary.log`.
