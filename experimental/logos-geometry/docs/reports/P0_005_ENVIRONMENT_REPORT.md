# P0-005 environment report

## Reference and baseline

- Pinned Penpot reference: `aa12e5208136804cbf8f80870bd4f36c69bee438`.
- Reference checkout status was empty at inspection. Final verification records
  the same commit and an empty status in `results/reference-integrity-final.log`.
- P0-004 baseline: `cargo fmt --check`, native tests, 20 matrix differential
  fixtures, and 52 geometry differential fixtures passed. Logs are under
  `results/p0-005-baseline-*.log`.
- Historical fixtures and the protected reference source were not edited.

## Local tools

| Tool | Observed version or state |
|---|---|
| OS / host | Linux x86_64 |
| CPU | AMD Ryzen 9 7845HX; 24 logical CPUs |
| Rust | rustc 1.93.0, LLVM 21.1.8 |
| Cargo | 1.93.0 |
| wasm target | `wasm32-unknown-unknown` installed |
| wasm-bindgen CLI | 0.2.126 |
| wasm-pack | 0.13.1; not needed for build |
| Node.js | 26.10.0 |
| npm | 12.2.0 |
| pnpm | 10.28.2, invoked from the local Corepack cache; no PATH command |
| React / React DOM | 19.3.1 |
| Vite | 8.3.8 |
| TypeScript | 5.9.3 |
| Playwright | 1.64.1 |
| Browser | Playwright Chromium headless shell; system Firefox 159.0.1 installed, not qualified |

## Capacity and renderer interface

At inspection, `/tmp` was a 16 GiB tmpfs with 7.5 GiB available. The host had
30 GiB RAM, 1.5 GiB reported available, and 8.8 GiB swap in use. These values
are point-in-time readings on a busy shared machine; timings may vary.

The pinned Penpot renderer inspection found `src/math.rs` uses Skia-backed
`f32` aliases for Point, Rect, Matrix, and Bounds. The playground keeps the
canonical geometry and WASM interface in `f64`; Canvas 2D consumes JavaScript
numbers and canvas backing dimensions are scaled by device pixel ratio. No
Penpot renderer source was changed.

## Commands

The exact commands and local launch URL are in
[`apps/geometry-playground/README.md`](apps/geometry-playground/README.md).
No Docker or database service is required. Dependency versions are pinned in
the package manifest and lockfile; Cargo uses committed lockfiles and offline
builds.
