# LOGOS-P0-005 execution report

## Decision

The integration proof is complete. The actual P0-004 Rust geometry crate
builds to release WebAssembly and runs in a local React application. Four
Playwright Chromium tests pass. The exact recommendation appears at the end.

## Acceptance gates

| Gate | Result | Evidence |
|---|---|---|
| I0 | PASS | Pinned source commit and clean status: `results/reference-integrity-final.log` |
| I1 | PASS | Core fmt/tests and 20 matrix + 52 geometry differential cases: `results/p0-005-baseline-*.log` |
| I2 | PASS | Release wasm32 build from local core: `results/wasm-build-final.log` |
| I3 | PASS | Typed client, generated bindings, adapter tests, browser geometry probes |
| I4 | PASS | Local Vite app and runbook; no Docker/database dependency |
| I5 | PASS | Browser create/select/move/resize/rotate/reset flows |
| I6 | PASS | Nonzero Rust operation count; browser checks build hash and loaded adapter |
| I7 | PASS | 4/4 Playwright Chromium tests: `results/playwright-final.log` |
| I8 | PASS | DPR, app zoom, pointer conversion, pivot, scale, edge and coordinate probes |
| I9 | PASS | Two shapes keep independent rotations and selection |
| I10 | PASS | Missing WASM asset fails visibly, without TS fallback |
| I11 | PASS | Native, WASM bridge/batch, 100/1000 scene timing and memory recorded |
| I12 | PASS | Source/toolchain hash and generated WASM SHA documented |
| I13 | PASS | Native-only commands used; no Docker/Compose execution |
| I14 | PASS | Protected source remained at pinned clean commit; no protected data touched |
| I15 | PASS | Portable ZIP, archive integrity, manifest, and SHA-256 verified |

## Answers to the mission questions

1. **Rust in browser:** Yes. The browser loads the release module built from
   `logos-geometry`; the operation counter increases during real interactions.
2. **Boundary:** The TypeScript client has explicit types and documents array
   layouts, ownership, errors, version checks, and memory behavior.
3. **Local use:** Yes. The runbook starts the app with pinned local Node/pnpm,
   Rust, and wasm-bindgen tools; it needs no container or database.
4. **Interactions:** Rectangle creation, selection, document-space movement,
   local-axis resize, rotation, bounds inspection, reset, and independent
   shapes work in the browser.
5. **Geometry:** Rust implements the qualified P0-004 semantics used in the
   playground. The app's rotated selection is reference-compatible AABB
   containment, and the UI labels the limit.
6. **Hit testing:** Axis-aligned rectangle point containment is supported.
   Rotated selection uses its AABB; exact polygon hit testing is not claimed.
7. **Browser tests:** All four Playwright Chromium tests pass.
8. **Costs:** Browser transformed bounds measured 1.25 µs/call; batches of 100
   and 1,000 measured 0.0127 ms and 0.111 ms median. Initialization, native
   timings, and memory are in the performance report/raw evidence.
9. **Scene scale:** Interaction-to-canvas measured 11.3 ms at 100 shapes and
   43.2 ms at 1,000 shapes on this run.
10. **Reliability:** Missing WASM fails visibly; malformed/non-finite values
    are rejected; lifecycle cleanup and refresh are exercised. No TS geometry
    fallback exists.
11. **Not implemented:** Exact rotated polygon selection, persistence, real
    Penpot document/render integration, collaboration, and other editor
    geometry domains remain outside this slice.
12. **Regressions:** P0-003/P0-004 native formatting, tests, 20 matrix and 52
    geometry fixtures passed before integration; adapter tests also pass.
13. **Penpot source:** The original pinned source remains unchanged and clean.
14. **Execution:** Native local tools only; no Docker or database was used.
15. **Reusable base:** Suitable as a proof-of-concept foundation for future
    React Workspace work, subject to the risks in
    `REMAINING_INTEGRATION_RISKS.md`; it is not production Workspace integration.

## Local runbook

See [`apps/geometry-playground/README.md`](apps/geometry-playground/README.md)
for prerequisites, the exact pinned commands, and the local URL. Commands were
verified during this execution.

## Package

Portable review archive: `P0_005_REVIEW.zip`. Its SHA-256 is stored in
`P0_005_REVIEW.zip.sha256`; `P0_005_SHA256SUMS` lists included file hashes.
Archive and checksum checks are recorded in `results/package-final.log`.

**RUST/WASM REACT INTEGRATION QUALIFIED**
