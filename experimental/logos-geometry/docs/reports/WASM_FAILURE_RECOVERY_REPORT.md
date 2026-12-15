# WASM failure and recovery report

## Checked behavior

- Missing `.wasm` asset: Playwright aborts the request. The UI shows the
  explicit module error and states that Rust calculations are disabled until
  load succeeds. The app exposes no geometry client and does not fall back to
  TypeScript calculations. Evidence: `results/browser-wasm-failure-evidence.json`.
- Invalid geometry: adapter rejects non-finite coordinates, malformed matrix
  and batch layouts, oversized batches, and derived non-finite results. Native
  adapter unit tests cover representative malformed/non-finite inputs.
- Initialization lifecycle: React effect initializes the module and handles
  unmount cleanup. Reload test confirms successful fresh initialization and
  no persisted shape state.
- Interaction lifecycle: browser acceptance repeats create, drag, resize,
  rotation, selection, reset, and reload. Pointer listeners are scoped to the
  canvas/app lifecycle; `ResizeObserver` is disconnected during cleanup.
- High DPI: DPR 2 rendering was exercised and canvas backing dimensions were
  checked against CSS size.

The normal successful browser scenario reports no console errors and no failed
network requests. A browser can retry a failed module load from the visible
error state. Rust-owned output vectors are copied to JS and freed at each call;
the app retains no WASM memory views, so memory growth cannot detach retained
application buffers.

## Limits

The test covers a blocked asset and validation errors, not arbitrary browser
out-of-memory, tab termination, or every possible failed HTTP status. React
StrictMode is enabled in the app; the development lifecycle and browser
reload were exercised, but there is no heap profiler leak test. The module is
small and stateless, with no persistent Rust allocation between calls.
