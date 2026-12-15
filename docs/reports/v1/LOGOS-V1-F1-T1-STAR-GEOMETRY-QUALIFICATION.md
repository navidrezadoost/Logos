# LOGOS-V1-F1-T1 — Star Geometry Regression Qualification

Status: AUTHOR DELIVERY ONLY. Isolated test-only candidate, no push / merge /
deploy / Docker / live. Production Polygon and Star behavior is unchanged.

## 1. Objective

Close the independent F1 geometry-test gap for the Star tool by adding direct
Star geometry assertions to the common geometry test suite, and by registering
that suite so it actually runs, without changing production Polygon/Star
geometry.

## 2. Baseline and provenance

- Base worktree created from exact Q3:
  `e2d728f66d339e37b1b4e8c2ee5ba028e10c4846`
  (`logos/v1-q3-scss-browser-qualification`).
- Fresh, isolated worktree: `logos/v1-f1-t1-star-geometry`
  (`/home/navidrezadoost/logos-wt/v1-f1-t1-star-geometry`).
- Parent (unchanged): `e2d728f66d`.
- Candidate SHA: the delivery commit on `logos/v1-f1-t1-star-geometry`
  (read with `git rev-parse`; not embedded to avoid a self-referential hash).
- F1, Q3, F2, F4-C1, and the protected checkout were not modified.

## 3. Real-implementation note

The Star vertex formula lives in
`app.main.data.workspace.drawing.polygon` (`points-for`, :star branch), a
frontend namespace. The dependency goes one way (frontend depends on common),
so a Common test cannot load that namespace. The test therefore replicates
the `points-for` vertex formula and is kept in lock-step with it, while
exercising the real shared path pipeline it feeds
(`path.segment/points->content`, `path/calc-selrect`,
`path/update-geometry`, `grc/rect->points`, `grc/make-rect`). No geometry
function is mocked.

## 4. What changed (test-only)

### 4.1 Newly registered test namespace

`common/test/common_tests/types/polygon_geometry_test.cljc` existed since F1
but was **not listed** in `common/test/common_tests/runner.cljc`, so it never
ran in the Common suite. The focused run before this change failed with
`Unknown test namespace: common-tests.types.polygon-geometry-test`.

The runner now requires and registers `common-tests.types.polygon-geometry-test`
in both the `:require` list and `test-namespaces`.

### 4.2 Star geometry assertions

Added to `common/test/common_tests/types/polygon_geometry_test.cljc`:

- `star-has-ten-alternating-outer-and-inner-vertices`
  Exactly 10 vertices; radius factors alternate `1.0` (outer) and `0.5`
  (inner); `:outer?` alternates `true/false`.
- `star-inner-to-outer-radius-ratio-is-one-half`
  Each vertex's radius factor measured on the axis-undo unit circle equals
  `0.5` (odd) or `1.0` (even), within `1e-6`. Guards the 1:0.5 construction.
- `star-first-vertex-sits-at-the-top`
  Vertex 0 has the rect-center x and the rect-top y, and no vertex is above
  it (topmost point).
- `star-honours-non-square-drag-rect`
  Wide/short drag rect: 10 vertices, correct alternation, horizontal spread
  over 90% of width, positive height, and the selrect inside the drag rect.
- `star-selrect-fits-inside-the-drag-rect`
  Selrect within the drag rect, strictly smaller in width and height, top
  vertex touching the drag top edge, and left edge at the scaled spike
  (`4.89434837048465`) rather than `0`.
- `star-shape-box-matches-derived-selrect`
  Shape `:x/:y/:width/:height` equal the derived selrect from
  `update-geometry`, and the stored box is not the drag rect.
- `star-is-symmetric-under-reverse-drag`
  Reverse drag normalises to the same rect; same points and selrect as the
  forward drag.

Numeric comparisons use `mth/close?` (default `0.001`) for selrect deltas and
an explicit `1e-6` tolerance for the ratio and per-vertex checks.

The two original Polygon tests and their 11 assertions are unchanged and
still pass.

## 5. Verification results

### 5.1 Focused common geometry test

`node target/tests/test.js --focus common-tests.types.polygon-geometry-test`

- Before registration: exited 1, `Unknown test namespace`.
- After changes: **9 tests, 74 assertions, 0 failures, 0 errors.**
  - Polygon: 2 tests, 11 assertions (preserved).
  - Star: 7 tests, 63 assertions (new).

### 5.2 Full common suite

`node target/tests/test.js`

- **1457 tests, 35733 assertions, 0 failures, 0 errors.**

### 5.3 Negative controls (temporary copies, restored)

Each regression was introduced in a temporary copy of the test file, built,
run focused, and then the correct file was restored (byte-identical to the
backup, re-verified by `diff`).

| Deliberate regression | Focused result | Detected |
|---|---|---|
| Inner radius `0.5` -> `0.6` | 6 failures | yes |
| Star `point-count` `10` -> `9` | 6 failures | yes |
| Top vertex angle shifted by `+0.5` rad | 4 failures | yes |

After restore: 9 tests, 74 assertions, 0 failures. The test detects ratio,
vertex-count, and orientation regressions.

## 6. Separate assessment — zero-extent drags

Finding (not fixed here; this candidate is test-only):

- `grc/make-rect` clamps width and height to a `0.01` minimum (see
  `common/src/app/common/geom/rect.cljc`). A zero-extent drag therefore
  produces a near-degenerate but finite star: a `0.01 x 0.01` rect yields a
  selrect of about `0.0095 x 0.009` at the drag origin.
- This is a robustness edge case, not a correctness defect on the normal
  path. The drawing handler also rejects movement below a 10px zoomed
  distance before updating, so users rarely reach a true zero-extent shape
  interactively.
- Recommendation, out of scope for this candidate: decide policy for
  sub-pixel stars (clamp to a visible minimum, drop the shape, or keep the
  `0.01` floor). No clamp and no configurable side-count control are added
  here because the directive restricts this deliverable to tests.

## 7. Constraints honored

- No production Polygon/Star geometry change.
- No clamp, no side-count control.
- Test-only changes: one test file, one runner registration line set, this
  report.
- No Docker, push, merge, deploy, or live action.
- Protected checkout and its 49 dirty entries untouched; F1, Q3, F2, F4-C1
  untouched.

## 8. Commit contents

- `common/test/common_tests/types/polygon_geometry_test.cljc` (Star tests)
- `common/test/common_tests/runner.cljc` (register the test namespace)
- `docs/reports/v1/LOGOS-V1-F1-T1-STAR-GEOMETRY-QUALIFICATION.md` (this file)
