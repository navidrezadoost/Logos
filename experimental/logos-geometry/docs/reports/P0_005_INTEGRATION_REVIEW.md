# P0-005 integration review

## Boundary

The minimal usable boundary is React event/state handling → typed
`GeometryClient` → generated wasm-bindgen bindings → thin
`logos-geometry-wasm` adapter → canonical `logos-geometry` crate. The core
remains a native Rust library and carries no browser dependency. Geometry
operations used by the app run in Rust: constructors, transforms, bounds,
containment, overlap, and pointer conversion. TypeScript positions shapes and
coordinates the UI; it does not implement a competing geometry algorithm.

## Review findings

- **Type safety:** generated bindgen signatures are wrapped with explicit
  client types and fixed output layout checks. Runtime manifest/version/hash
  checks prevent a stale generated module from being used.
- **Ownership:** inputs are marshalled for calls; Rust returns owned vectors
  copied into JS-owned arrays. No raw pointers or retained views cross the
  boundary. This is simple and safe; zero-copy is not used.
- **ABI:** the ABI and array strides are documented in
  `WASM_GEOMETRY_ABI.md`. Version 0.1.0 is a proof-of-concept contract. Future
  changes need a version bump and regenerated TypeScript declarations.
- **Numerics:** f64 is retained up to Canvas 2D. Tested edge cases and
  operation-specific tolerances are listed in the precision report. Rotated
  selection is explicitly AABB based, not exact polygon containment.
- **State/render split:** React owns document state and interaction mode;
  Rust computes geometry; Canvas 2D renders Rust-returned corners and bounds.
- **Testing:** native tests and differential suites protect the Rust subset;
  browser tests validate actual WASM execution, interactions, failure state,
  and representative scene sizes.
- **Cost:** per-call JS/WASM outputs allocate and copy. Batch calls reduce
  bridge overhead. The measured 1000-item batch is 0.111 ms median in this
  browser run, while canvas scene time includes scheduling and draw work.

## Future Workspace use

This integration is a viable small foundation for a future React Workspace:
the core can be reused natively, the wasm adapter stays separate, and the
client has a typed/version-checked contract. Before production reuse, stabilize
the ABI, add broader browser and lifecycle coverage, integrate a real document
model and renderer, qualify exact selection semantics if required, and measure
representative editing workloads. No Penpot production call sites were
replaced and no Clojure code was removed.
