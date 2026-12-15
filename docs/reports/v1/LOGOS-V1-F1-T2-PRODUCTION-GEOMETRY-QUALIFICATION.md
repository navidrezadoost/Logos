# LOGOS-V1-F1-T2 — Production-Linked Star Geometry Qualification

Status: AUTHOR DELIVERY ONLY. Isolated test-only candidate, no push / merge /
deploy / Docker / live. Production Polygon and Star behavior is unchanged.

## 1. Objective

Close the gap left by F1-T1. F1-T1 tested a Star vertex formula that
**replicated** `app.main.data.workspace.drawing.polygon/points-for` inside a
Common test, because the Common module can't depend on a frontend namespace.
That replication could drift from production without any test noticing.

T2 removes the duplication. It calls the **real production functions**
(`points-for` and `update-shape`, both private in
`app.main.data.workspace.drawing.polygon`) through their var objects from a
frontend CLJS test, and asserts on the shapes those functions actually build.

## 2. Baseline and provenance

- Isolated worktree: `logos/v1-f1-t2-production-geometry`
  (`/home/navidrezadoost/logos-wt/v1-f1-t2-production-geometry`).
- Parent (unchanged): exact F1-T1 commit
  `332f393fdee1c6821d43100dc100d58fdd992f8b`
  (`logos/v1-f1-t1-star-geometry`).
- Candidate SHA: the delivery commit on `logos/v1-f1-t2-production-geometry`
  (read with `git rev-parse`; not embedded to avoid a self-referential hash).
- Production geometry file
  `frontend/src/app/main/data/workspace/drawing/polygon.cljs` was **not
  modified**. Before and after the negative control its SHA-256 was
  `b1fefea2ba41b9e27ea90a1e6c443e943d4a287e35b230de04c9abc91749e0e1`.
- F1, Q3, T1, F2, F4-C1, and the protected checkout were not modified.

## 3. Real-implementation note

`points-for` and `update-shape` are `defn-` (private). The test dereferences
their vars with `@#'poly/points-for` and `@#'poly/update-shape`, the same
pattern the frontend suite already uses elsewhere (for example
`refs_test.cljs`). No production change was needed to make them callable.

`update-shape` is the function the drawing handler runs on every pointer
move. It turns the drag rectangle into a closed path content with
`path.segment/points->content`, derives a selrect with `path/calc-selrect`,
and stores `:x/:y/:width/:height` from that selrect. Testing it covers the
whole Star pipeline rather than a copy of one formula:

- vertex generation,
- radius alternation (1.0 outer, 0.5 inner),
- first vertex pointing up,
- non-square drags,
- reverse drag,
- and selrect/shape-box agreement.

Shapes are built with the real `cts/setup-shape`, matching how the handler
builds its initial shape. No geometry function is mocked or re-implemented.

## 4. What changed (test-only)

### 4.1 New test namespace

`frontend/test/frontend_tests/data/workspace_drawing_polygon_test.cljs`

Six deftests, all against the real production code:

- `star-draw-produces-ten-alternating-vertices`
  Real `points-for` returns 10 points; the shape from the real `update-shape`
  carries exactly 10 path vertices (read from `:content`), plus a `:content`
  and a `:selrect`.
- `star-vertices-alternate-outer-and-inner-radii`
  Each real vertex's radius factor on the axis-undone unit circle equals
  `0.5` (odd index) or `1.0` (even index), within `1e-5`.
- `star-first-vertex-points-up`
  Vertex 0 sits at the rect-center x and rect-top y, and no vertex is above
  it.
- `star-honours-non-square-drag`
  Wide, short drag: 10 real vertices; the produced selrect stays inside the
  drag rect.
- `star-selrect-agrees-with-shape-box`
  The shape box the handler stores equals the derived selrect, and the star
  is strictly smaller than the drag rect.
- `star-reverse-drag-matches-forward-drag`
  Swapped corners normalise via `make-rect`; the reverse drag produces the
  same `:points`, the same content vertices, and the same selrect.

`content-vertices` reads the path vertices the production code wrote
(`:move-to` / `:line-to` params). The shape's `:points` is the four-corner
bounding box (`rect->points` of the selrect), not the vertex list, so the
vertex tests read `:content` and the box tests read `:selrect`/`:points`.

### 4.2 Runner registration

`frontend/test/frontend_tests/runner.cljs` now requires and registers
`frontend-tests.data.workspace-drawing-polygon-test` in both the `:require`
list and `test-namespaces`.

## 5. Verification results

### 5.1 Focused frontend test

`node target/tests/test.js --focus frontend-tests.data.workspace-drawing-polygon-test`

- **6 tests, 64 assertions, 0 failures, 0 errors.**

### 5.2 Full frontend suite

`node target/tests/test.js`

- **1488 tests, 6295 assertions, 0 failures, 0 errors.**
  (1482 before this change plus the 6 new tests.)

### 5.3 Common suites (unchanged code, re-run for the record)

`cd common && pnpm run build:test && node target/tests/test.js` (CLJS/Node):

- **1457 tests, 0 failures, 0 errors.** (~35 700 assertions; see 5.4.)

`cd common && clojure -M:test` (JVM/kaocha):

- **1520 tests, 0 failures.** (~35 900 assertions; see 5.4.)

### 5.4 Why 1457 (Node) and 1520 (JVM) differ

The two Common runners discover tests differently:

- **CLJS/Node** (`node target/tests/test.js`) runs the fixed `test-namespaces`
  list in `common/test/common_tests/runner.cljc`. That list is platform-
  filtered: a namespace only enters the CLJS build when its file has a CLJS
  body. `common-tests.fressian-test` is `#?(:clj ...)` (JVM only) and
  `common-tests.fonts-test` is `#?(:cljs ...)` (CLJS only), and a few test
  bodies are reader-conditional.
- **JVM/kaocha** (`clojure -M:test`) globs `test/**/*.clj` and `*.cljc`, so it
  picks up the JVM-only `fressian-test` (42 deftests) and file.
- The 63 test difference (1520 - 1457) is this platform split (the JVM-only
  `fressian-test` deftests plus reader-conditional deftest bodies). The
  earlier "1,513 JVM" figure was measured before T1 added 7 Star deftests
  (1513 + 7 = 1520).

Assertion **counts** vary slightly between runs in **both** runners (for
example the CLJS run reported 35 705 and 35 733 on two consecutive runs; the
JVM run reported 35 941, 35 953 and 35 985). This is pre-existing: many
Common tests use random data (`uuid/next`, randomized generators), and some
assertions run inside `doseq` over that data. The **test count is stable**
(1457 / 1520) and every run reports **0 failures**. T2 adds no
randomization, so this variance is not caused by this candidate; fixed
assertions live in the frontend suite (6295), which uses seeded fixtures.

### 5.5 Negative control (production change, disposable copy, restored)

The goal is to prove the new test fails when production geometry actually
changes. The change was made **in the production file** for the duration of
the probe, then reverted, and the file hash re-verified.

| Step | Action | Result |
|---|---|---|
| 1 | Record production SHA-256 | `b1fefea2...` |
| 2 | Change inner radius `0.5` -> `0.6` in `points-for` | edited |
| 3 | Rebuild (`clojure -M:dev:shadow-cljs compile test`) | exit 0 |
| 4 | Focused run | **5 failures, 6 tests** |
| 5 | Revert to `0.5` | edited |
| 6 | Re-verify SHA-256 | `b1fefea2...` (matches step 1) |
| 7 | `git status` on production file | clean (no diff) |
| 8 | Rebuild | exit 0 |
| 9 | Focused run | **6 tests, 64 assertions, 0 failures** |

The failure came from both the radius-alternation test (factor `0.6` vs
expected `0.5` on the five inner vertices) and the selrect/shape-box size
tests (the shape grew). So the test tracks the **real** production geometry,
not a host-side copy: a one-number change in `points-for` breaks it.

## 6. Limitations

- The tests call private functions by var. If `points-for` or `update-shape`
  is renamed or the `points->content` segment shape changes, the tests need a
  small update. This is a narrower contract than a fully public API but is
  stronger than the F1-T1 replica because it reads production output.
- The frontend suite is CLJS/Node. It does not run in the Common JVM/kaocha
  runner; the two suites are complementary (see 5.4).
- Assertion totals for the Common suites are non-deterministic because of
  pre-existing random-data tests (see 5.4). Test counts and failures are
  deterministic.

## 7. Constraints honored

- No production Polygon/Star geometry change (verified by hash before and
  after the negative control).
- No formula duplication in the delivered test: it calls production.
- Test-only changes: one test file, one runner registration line set, this
  report.
- No Docker, push, merge, deploy, or live action.
- Protected checkout and its 49 dirty entries untouched; F1, Q3, T1, F2,
  F4-C1 untouched.

## 8. Commit contents

- `frontend/test/frontend_tests/data/workspace_drawing_polygon_test.cljs`
  (production-linked Star geometry tests)
- `frontend/test/frontend_tests/runner.cljs` (register the test namespace)
- `docs/reports/v1/LOGOS-V1-F1-T2-PRODUCTION-GEOMETRY-QUALIFICATION.md`
  (this file)
