# LOGOS-P0-004 execution report

## Outcome

**RUST GEOMETRY CORE QUALIFIED**

The declared geometry subset matches the pinned Penpot reference on all
authentic fixtures and mandatory acceptance gates. This qualifies the native
subset only; it does not claim full geometry parity or live editor integration.

## Implemented

- `Point`: component add, subtract, multiply, distance, explicit approximate
  comparison, and affine transform.
- `Rect`: Penpot-compatible construction and default, minimum dimensions,
  corner normalization, points and center, point enclosure, AABB from points
  and bounds, exact rectangle containment, tolerant point containment and
  overlap, source-compatible clipping, union, and corner transformation.
- `Bounds`: ordered four transformed points, affine transform, AABB conversion,
  and source-composed union.
- Existing `Matrix` contract remains the P0-003 six-value `f64` API.

Reference functions: `point.cljc` (`point`, arithmetic, `distance`, `close?`,
`transform`); `rect.cljc` (`make-rect`, `corners->rect`, `rect->points`,
`rect->center`, `points->rect`, `bounds->rect`, `join-rects`, containment,
overlap, `clip-rect`); `shapes/common.cljc` and `shapes.cljc` (transformed
points and bounding boxes); and `matrix.cljc` for affine behavior.

## Verification

- 52 authentic fixture cases generated from a fresh native Clojure oracle run:
  PASS, zero mismatches. Cases cover point operations, rectangle dimensions and
  edges, touching and near-tolerance behavior, disjoint clip behavior, unions,
  bounds, rotations, negative scales, transform chains, large coordinates,
  tiny dimensions, and signed zero.
- Non-finite behavior: Clojure probe and Rust tests confirm Rect fallback,
  `points->rect` nil/`Option::None`, and raw point arithmetic propagation.
- Existing Matrix suite: all Cargo tests pass; P0-003 differential: 20 cases,
  zero mismatches.
- Property tests: 10,000 seeded geometry iterations pass with seed
  `0x4c4f474f53503034`; existing matrix properties also pass.
- `cargo fmt --check` and `cargo test --offline`: PASS.
- Optimized varying-input geometry and matrix benchmarks executed. Historical
  P0-003 benchmark numbers remain in their original report; the harness was
  improved and the updated measurements are recorded separately.
- Maintainability review found no blocking defect. The renderer boundary
  documents canonical `f64` values and future `f32` conversion policy.
- Execution used native Rust and Clojure only. No Docker command ran.
- Pinned reference remained at `aa12e5208136804cbf8f80870bd4f36c69bee438`
  with a clean status and no diff. No production Penpot source or protected
  data was modified.

## Acceptance gates

| Gate | Status | Evidence |
|---|---|---|
| G0 Reference clean and pinned | PASS | `P0_004_BASELINE_INTEGRITY.md`; final integrity check |
| G1 Matrix tests and differential | PASS | `results/cargo-test-final.log`; `results/matrix-differential-final.log` |
| G2 Source contracts verified | PASS | `GEOMETRY_REFERENCE_CONTRACT.md`; fixture provenance |
| G3 Canonical types documented | PASS | `GEOMETRY_DOMAIN_DESIGN.md` |
| G4 Authentic fixtures generated | PASS | 52-case `GEOMETRY_GOLDEN_FIXTURES.json` |
| G5 Rust implementation compiles | PASS | final offline tests and release benches |
| G6 Geometry differential | PASS | `results/geometry-differential.log`, 52/52 |
| G7 Boundary cases qualified | PASS | fixture cases, oracle probe, and unit tests |
| G8 Property tests | PASS | 10,000 seeded iterations |
| G9 Benchmark integrity | PASS | `P0_003_BENCHMARK_INTEGRITY_REVIEW.md` |
| G10 Geometry benchmark | PASS | `GEOMETRY_BENCHMARK_REPORT.md` and raw logs |
| G11 Renderer/WASM boundary | PASS | `GEOMETRY_WASM_RENDERER_BOUNDARY.md` |
| G12 Quality review | PASS | `GEOMETRY_IMPLEMENTATION_REVIEW.md` |
| G13 No Docker | PASS | native command record and logs |
| G14 Protected resources preserved | PASS | pinned reference clean; changes task-local |
| G15 Evidence package | PASS | `P0_004_REVIEW.zip` and SHA-256 file |

## Remaining scope

Shape records, modifiers, path and polygon intersections, strokes, text,
serialization, application schemas, production FFI, renderer integration, and
browser/WASM performance remain outside this slice. See
`REMAINING_GEOMETRY_RISKS.md`.

## Evidence package

Portable archive: `P0_004_REVIEW.zip` (88 files). Its SHA-256 is recorded in
`P0_004_REVIEW.zip.sha256`. The archive includes the implementation, tests,
live oracle and differential scripts, fixtures, reports, and raw evidence logs.
