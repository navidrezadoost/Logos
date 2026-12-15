# WASM and browser performance report

## Method

All browser measurements use release-optimized WASM in the Chromium headless
test context. Numeric loops vary inputs and accumulate checksums so their
results remain observable. The browser reports `performance.now()` values;
small values are quantized by its timer and include generated JS bridge work,
allocation, and returned array copies where applicable. Scene interaction-to-
canvas time includes React state updates, scheduling, batch geometry, and
Canvas 2D drawing. These are proof-of-concept measurements, not predictions
for the Penpot Workspace.

## Measurements

| Path | Observed result |
|---|---:|
| Rust native transformed bounds | 17.52 ns/op median, 11 x 1,000,000-op samples |
| WASM initialization | 13 ms in the acceptance browser session |
| WASM transformed bounds | 1.25 µs/call, 6,000 calls / 7.5 ms |
| JS-to-WASM scalar diagnostic getter | 0.012 µs/call, 50,000 calls / 0.6 ms; timer resolution dominates |
| Batch 100 transformed bounds | 0.0127 ms/batch median, 1,000 batches per sample |
| Batch 1,000 transformed bounds | 0.111 ms/batch median, 100 batches per sample |
| 100-shape scene interaction-to-canvas | 11.3 ms |
| 1,000-shape scene interaction-to-canvas | 43.2 ms |
| WASM linear memory capacity observed | 1,310,720 bytes (1.25 MiB) |

The 100-shape scene's individual batch time rounded to 0.0 ms. The 1,000
shape batch was reported as 0.1 ms. Both values are near timer granularity;
the repeated batch loops are more useful for comparing computational scale.
The host was memory pressured, and native p10/p90 run times varied with shared
machine load. See raw browser samples in `results/wasm-browser-benchmark.json`
and native measurements in `results/p0-005-native-benchmark.log`.

## Interpretation

The tests prove that batching 1,000 geometry queries is practical in the
measured browser context and that a 1,000-shape canvas scene completes a
measured interaction-to-canvas cycle in 43.2 ms on this run. They do not prove
a speedup over Penpot or establish production frame-rate behavior. The
scalar-getter estimate is especially low precision because 0.6 ms total is
close to timer granularity. No direct cross-language microbenchmark against
the same JS implementation is relevant because the app deliberately has no TS
geometry duplicate.
