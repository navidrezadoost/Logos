# WASM build report

## Build path

`packages/geometry-client/build-wasm.mjs` hashes the P0-004 geometry
crate, adapter sources, Cargo manifests/lockfiles, and rustc version. It builds
the local `logos-geometry` dependency as a release `wasm32-unknown-unknown`
module with Cargo `--offline --locked`, then runs the matching
`wasm-bindgen --target web` CLI. Generated JavaScript and WebAssembly stay in
the ignored package build directory; only source and build configuration are
committed.

Reproduce from the repository root:

```sh
npx --yes pnpm@10.28.2 wasm:build
```

The script fails if wasm-bindgen CLI is not 0.2.126. It writes
`src/wasm/build-info.json`; the browser compares the exported adapter version
and source hash to that manifest before it enables the geometry UI.

## Qualified build identity

- Adapter: `logos-geometry-wasm` 0.1.0.
- Core: local `rust/logos-geometry` P0-004 implementation.
- Target: `wasm32-unknown-unknown`, release profile.
- rustc: 1.93.0.
- wasm-bindgen: 0.2.126.
- Source/toolchain hash: `1c97622f394fe8f5c9df709a7bdefa7bfb6620d24a68e6c54928cd05eeca1898`.
- Generated WASM SHA-256: `82c5f9fbc690c0f54a5a4f650621e666caca501fb335767e1025d2f38814e6bf`.
- Optimized module: 46.62 KB (20.00 KB gzip in the Vite output).
- `rect_rotation_transform` was added so the document contract can persist
  the Rust-computed center-pivot transform and inverse. Existing P0-003/004
  core geometry source remains byte-identical to the P0-005 import.

Build output is recorded in `docs/reports/p0-006a-evidence/`. Browser evidence records the matching
version/hash and a nonzero operation counter after real interactions. A
separate test aborts the `.wasm` request and checks that the app displays an
explicit error without creating a TypeScript geometry client.

## Initialization and failure

The typed client calls the generated web binding's initializer once as the
React app mounts. Initialization errors stay in the explicit load error state;
retry is available. The app does not enable the workspace or run a second
geometry implementation if module loading or identity validation fails.
