# Logos geometry experiment

This directory preserves the qualified Rust geometry core and its thin
WebAssembly adapter from the retired `Logos-Native` prototype. It is an
isolated experiment. Penpot's renderer, common geometry, and production
application code do not depend on it. Do not replace or patch those systems
from this directory as part of cleanup.

## Contents

- `rust/logos-geometry`: native `f64` Matrix, Point, Rect, and Bounds types,
  tests, and benchmark harnesses.
- `rust/logos-geometry-wasm`: `wasm-bindgen` adapter around the same core.
- `reference/`: differential runners and pinned Penpot oracle generators.
- `docs/reports/` and `docs/reference/p0-002b/`: precision, ABI, provenance,
  compatibility contracts, authentic fixtures, and qualified test reports.
- `docs/contracts/`: the prototype's explicitly limited document boundary.

## Validation

From the Penpot repository root, use the module-local Rust toolchain pin and
run:

```sh
cargo test --offline --manifest-path experimental/logos-geometry/rust/logos-geometry/Cargo.toml
cargo test --offline --manifest-path experimental/logos-geometry/rust/logos-geometry-wasm/Cargo.toml
cargo build --offline --manifest-path experimental/logos-geometry/rust/logos-geometry-wasm/Cargo.toml --target wasm32-unknown-unknown --release
LOGOS_PENPOT_REFERENCE=/tmp/logos-penpot-reference-p0-r1/source python3 experimental/logos-geometry/reference/differential.py
LOGOS_PENPOT_REFERENCE=/tmp/logos-penpot-reference-p0-r1/source python3 experimental/logos-geometry/reference/geometry_differential.py
```

Differential runs use the pinned reference checkout and write generated
candidates under the ignored module-local `results/` directory. Cargo outputs
remain inside the module-local crate `target/` directories.

## License

The crates declare MPL-2.0. The MPL text and Penpot attribution are retained
in `LICENSE` and `LICENSES_AND_ATTRIBUTION.md`.
