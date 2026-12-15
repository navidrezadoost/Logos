# Native workspace performance report

## Method

Playwright Chromium ran headless on Linux at device pixel ratio 1. The same
editor loaded scenes with 1, 100, and 1,000 rectangles. Measurements use the
browser's high-resolution clock where available; small values are quantized
and include browser scheduling. These are one-run diagnostics, not a
cross-machine baseline or production limit. The P0-005 1,000-shape
interaction-to-canvas result of 43.2 ms remains historical evidence and is
not directly comparable to this run's synthetic pointer path.

## Results

| Rectangles | Geometry preparation | Save acknowledgment | Render scheduling | WASM batch | Canvas draw | Synthetic interaction to canvas | WASM memory |
|---:|---:|---:|---:|---:|---:|---:|---:|
| 1 | 0.5 ms | 4.1 ms | 16.9 ms | 0.0 ms | 0.1 ms | 82.5 ms | 1,179,648 B |
| 100 | 0.6 ms | 7.6 ms | 29.7 ms | 0.1 ms | 0.1 ms | 81.7 ms | 1,179,648 B |
| 1,000 | 5.3 ms | 21.4 ms | 29.6 ms | 0.2 ms | 0.6 ms | 81.0 ms | 1,310,720 B |

WASM initialization measured 10.7 ms in the per-scene sample. Recorded route
cold start was 130.3 ms; the sample's dedicated hydration measurement was
7.5 ms. The browser reported no long tasks. The test also confirmed nonzero
canvas dimensions and rendered pixels.

## Interpretation and limits

Scene preparation, WASM batch, and canvas draw remained below 6 ms combined
at 1,000 shapes in this sample. The approximately 81–83 ms interaction
measurement includes Playwright pointer setup, three movement steps, and two
animation frames; it is dominated by automation/frame scheduling and should
not be read as geometry latency. Save acknowledgment rose to 21.4 ms at 1,000
shapes. This is consistent with whole-document IndexedDB persistence and
deserves measurement on representative user hardware.

The editor redraws the canvas when document state changes. This run does not
isolate React render cost from browser paint or establish sustained drag,
large-scene, memory-growth, or multi-minute leak behavior. No renderer change
was justified by this evidence.
