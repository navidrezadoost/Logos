# LOGOS-V1-F5 — Native PNG/SVG Export Artifact Qualification

Status: AUTHOR DELIVERY ONLY. Isolated test-only candidate, no push / merge /
deploy / live / Docker. No production source changed.

Author verdict: **PASS** for the native headless Skia render path (the code
that actually encodes PNG and SVG bytes). The end-to-end path from a live
backend `get-page` into the exporter, and the Playwright screenshot path, are
**NOT VERIFIED** here (see §6).

## 1. Objective

Prove that LOGOS produces usable image export artifacts: a valid, decodable
PNG with nonzero dimensions and the expected visible pixels, and a valid SVG
document with the expected geometry. Add a case with more than one graphical
object and with text. Run only with native dependencies on loopback; no Docker.

The test must exercise the real code that turns a scene into bytes, decode the
bytes, and fail when the render is blank or wrong. Mocked output that reports
PASS is not acceptable.

## 2. Baseline and provenance

- Isolated worktree: `/home/navidrezadoost/logos-wt/v1-f5-export-artifact`,
  branch `logos/v1-f5-export-artifact`.
- Parent (unchanged): exact T2 commit
  `952d605f559117edf8afc13098148dd5801d9410` (`logos/v1-f1-t2-production-geometry`).
- Candidate SHA: the delivery commit on `logos/v1-f5-export-artifact` (read
  with `git rev-parse`; not embedded to avoid a self-referential hash).
- No production source file was modified. Only one new test file and one
  runner registration line were added, plus this report.
- F1, Q3, T1, T2, F2, F4-C1, the `logos/v1-review` branch, frozen branches and
  the protected checkout (`74f4e30797`, 49 dirty entries) were not modified.

## 3. What actually runs

The exporter ships a **native headless Skia renderer compiled to WebAssembly**
(`render-wasm/render-wasm.wasm`) that runs inside Node with no browser, no GPU
and no backend. The exporter's `app.wasm` wrapper exposes the production entry
points:

- `app.wasm.serialize/serialize-scene!` — loads an `objects` map into the WASM
  shapes pool using the same per-shape serializers the workspace uses
  (`app.common.render-wasm.serialize-shape`).
- `app.wasm/render-shape-raster` — CPU raster encode to PNG/JPEG/WebP bytes
  (`render_wasm._render_shape_raster` -> `render/raster.rs`).
- `app.wasm/render-shape-svg` — vector SVG document bytes
  (`render_wasm._render_shape_svg` -> `render/svg/mod.rs`).

These are the exact functions the exporter calls when it renders a design.
Testing `serialize-scene!` + `render-shape-raster` + `render-shape-svg` runs
the real PNG encoder and the real SVG emitter on real editor shapes. The test
does **not** call the backend `get-page` RPC that normally supplies the scene
map; it assembles the scene with the same `app.common.types.shape/setup-shape`
the editor and exporter use. That one seam (scene acquisition) is the only
part not exercised (see §6).

Nothing is mocked: the PNG and SVG the renderer returns are decoded and
inspected in pure CLJS.

## 4. Native build (no Docker)

The WASM artifacts are gitignored build outputs. They were produced by
replicating the repo's `render-wasm/_build_env` `export` steps with a pinned
emscripten 4.0.6 already present in the local cache (no network install, no
Docker; `docker/devenv/Dockerfile` pins `EMSCRIPTEN_VERSION=4.0.6`):

```sh
# emscripten 4.0.6 (local cache), rust wasm32-unknown-emscripten
export EMSDK=/home/navidrezadoost/.cache/logos-p014b1-r3/emsdk
source "$EMSDK/emsdk_env.sh"

cd render-wasm
rustup target add wasm32-unknown-emscripten
cargo build --profile size --bin render_wasm -Z build-std=std,panic_abort \
    --target wasm32-unknown-emscripten
# copy_target_artifacts (export profile)
emcc ... -Oz -sENVIRONMENT=web,worker,node ...   # render-wasm.js/.wasm
cp artifacts -> exporter/resources/wasm/render-wasm.{js,wasm}
cp render_wasm_shared.js -> exporter/src/app/wasm/shared.js
```

Output produced:

| Artifact | Size |
|---|---|
| `exporter/resources/wasm/render-wasm.js` | 269 KB |
| `exporter/resources/wasm/render-wasm.wasm` | 16 MB |
| `exporter/src/app/wasm/shared.js` | 4069 B |

These are build outputs under gitignored paths; `git status` stays clean of
them.

## 5. Test build and run (native, loopback)

```sh
export JAVA_HOME=/usr/lib/jvm/java-27-openjdk
export PATH="/usr/lib/jvm/java-27-openjdk/bin:/usr/bin:$PATH"

# deps (first time)
cd exporter && pnpm install --ignore-scripts

# compile tests (0 warnings)
clojure -M:dev:shadow-cljs compile test

# run the exporter suite (no browser, no backend, no network)
PENPOT_SECRET_KEY=test-secret-key node target/tests/test.js
```

The exporter suite boots the WASM Skia renderer in-process. No PostgreSQL,
Valkey, Redis or backend is required; nothing listens on a port. No temporary
processes are left running.

## 6. What changed (test-only)

### 6.1 New test namespace

`exporter/test/exporter_tests/export_artifact_test.cljs`

It contains a full pure-CLJS PNG decoder (signature + chunk walk with CRC,
IHDR parse, zlib inflate via `node:zlib`, scanline unfilter with Paeth) and a
SVG string checker. Five deftests:

- `png-has-valid-signature-and-decodable-200x200-image`
  PNG signature `89 50 4E 47 0D 0A 1A 0A`; IHDR 200x200, bit depth 8, color
  type 6 (RGBA); decoded buffer is exactly `200*200*4` bytes; SHA-256 computed.
- `png-renders-the-expected-visible-shape`
  Per-pixel classification of the decoded raster. The red square covers
  exactly **14400** pixels (120x120). Background is white (non-blank).
  Text produced visible dark ink (black pixels > 0).
- `svg-is-a-valid-document-with-the-expected-geometry`
  Valid `<?xml ...?>`, `<svg width="200" height="200" viewBox="0 0 200 200">`,
  a red `<rect x="20" y="20" width="120" height="120">`, and a `<text>` span
  containing `Hello Logo`.
- `multi-object-scene-exports-both-shapes`
  Additional case with more than one graphical object: red square + blue
  circle. PNG shows the 80x80 red area and visible blue; SVG carries both the
  rect and the circle element (Skia emits a circle as `<ellipse>` with equal
  radii) in blue.
- `png-scale-doubles-the-raster`
  Scale 1 -> 200x200, scale 2 -> 400x400.

### 6.2 Runner registration

`exporter/test/exporter_tests/runner.cljs` now requires and registers
`exporter-tests.export-artifact-test` in both the `:require` list and
`test-namespaces`.

## 7. Verification results

### 7.1 Focused artifact tests

```sh
node target/tests/test.js --focus exporter-tests.export-artifact-test
```

- **5 tests, 27 assertions, 0 failures, 0 errors.**

### 7.2 Full exporter suite

```sh
node target/tests/test.js
```

- **22 tests, 68 assertions, 0 failures, 0 errors.**
  (Baseline on T2: 17 tests, 41 assertions. Delta: +5 tests, +27 assertions,
  all from this namespace.)

### 7.3 PNG artifact evidence (single-object scene: red square + text)

Render produced 2599 bytes; SHA-256
`1a1ac6f7785ae4146a819c72d631a1214b0ee8c6ab06d6cc4a916e2063fcf6ba`.

Independently decoded (the test's decoder, run standalone as well):

```
crc ok: true  IHDR 200x200  color-type 6 (RGBA)
dims 200x200
counts  red 14400  white 24891  black(text/ink) 296  other 413
sha256  1a1ac6f7785ae4146a819c72d631a1214b0ee8c6ab06d6cc4a916e2063fcf6ba
```

The red square area equals exactly `120*120 = 14400` pixels, the background is
white, and text ink is present: the render is real, not blank.

### 7.4 SVG artifact evidence (single-object scene: red square + text)

```xml
<?xml version="1.0" encoding="utf-8" ?>
<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" width="200" height="200" viewBox="0 0 200 200"><defs><clipPath id="clip0" clipPathUnits="userSpaceOnUse">
	<rect width="200" height="200"/>
</clipPath></defs><g clip-path="url(#clip0)">
	<rect fill="white" width="200" height="200"/>
	<rect fill="red" x="20" y="20" width="120" height="120"/>
	<text font-size="24" font-family="Source Sans Pro" x="20, 35.644531, ..." y="162">
			Hello Logo
	</text>
</g></svg>
```

### 7.5 SVG artifact evidence (multi-object scene: red square + blue circle)

```xml
<svg ... width="200" height="200" viewBox="0 0 200 200">...
	<rect fill="white" width="200" height="200"/>
	<rect fill="red" x="10" y="10" width="80" height="80"/>
	<ellipse fill="blue" cx="140" cy="50" rx="40" ry="40"/>
...</svg>
```

Both graphical objects are present with the right geometry and color.

### 7.6 Negative control (temporary probe, removed)

Goal: prove the pixel assertions can actually fail, i.e. a blank render is
detected rather than passing silently. A temporary probe rendered an **empty
white 200x200 frame** and ran the same red-pixel classification:

```
NEG red-count 0   ->  empty frame has zero red pixels
```

So the real test's `(= 14400 (:red counts))` genuinely discriminates a correct
render from a blank one. The probe file was deleted after the check; it is not
part of the delivery.

### 7.7 Formatting

```sh
clojure -Sdeps '{:deps {dev.weavejester/cljfmt {:mvn/version "0.13.0"}}}' \
  -M -m cljfmt.main check exporter/test/exporter_tests/export_artifact_test.cljs \
  exporter/test/exporter_tests/runner.cljs
# -> All source files formatted correctly
```

## 8. Limitations / not verified

- **Scene acquisition not exercised.** The test builds the scene map directly
  instead of calling the backend `get-page` RPC. The serialize + render path
  that turns a scene into PNG/SVG bytes is fully exercised; the step that
  fetches the scene from a live backend is not. That step needs a running
  backend + database and is out of scope for this artifact-only check.
- **Playwright screenshot path not exercised.** The exporter also has a
  browser screenshot path for some outputs; this test covers the native WASM
  render path only.
- **Fonts.** Text is rendered with the renderer's fallback font handling for
  raster/SVG; no font provisioning was needed on this path. Font fidelity
  against a specific uploaded font is not asserted.

## 9. Constraints honored

- No production source change (one test file, one runner registration, this
  report).
- Native build and run only: emscripten 4.0.6 from the local cache, Node test
  runner, no Docker, no network, no listening ports, no leftover processes.
- No push, merge, rebase, deploy, live action, or Docker.
- Protected checkout (`74f4e30797`, 49 dirty entries) and all frozen branches,
  plus F1/Q3/T1/T2/F2/F4-C1 and `logos/v1-review`, untouched.

## 10. Commit contents

- `exporter/test/exporter_tests/export_artifact_test.cljs` (native PNG/SVG
  artifact acceptance tests)
- `exporter/test/exporter_tests/runner.cljs` (register the test namespace)
- `docs/reports/v1/LOGOS-V1-F5-EXPORT-ARTIFACT-QUALIFICATION.md` (this file)
