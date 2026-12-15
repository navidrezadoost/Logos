# LOGOS-V1-Q3 — SCSS Build Repair and Browser Qualification

**Directive:** CTO / DEEPSEEK · Priority P0 · AUTHORIZED — NATIVE DEVELOPMENT ONLY
**Frozen inputs:** V1-F1 `f367916d2c6a6710aee7e7dff3a4352eb7526968`;
V1-Q2 `d076d8dbc4cd10d2657d756a2e4580acf6e15e0d`;
protected checkout `74f4e307977f132f3b06fa011bd5abe4c92281b9`.

**Outcome in one line:** The `$s-600` SCSS defect that blocked the Q2 CSS
build is fixed with the single missing spacing token, backed by a regression
test. The full native asset build now completes, the app `main`/`worker`
release compiles with 0 warnings, the frontend ClojureScript suite runs 1482
tests with 0 failures, and the Polygon/Star Playwright specs pass against a
server bound to `127.0.0.1` only.

---

## 1. Q3 identity and lineage

| Field | Value |
|---|---|
| Q3 branch | `logos/v1-q3-scss-browser-qualification` |
| Worktree | `/home/navidrezadoost/logos-wt/v1-q3-scss-browser-qualification` |
| Base (parent) | `f367916d2c6a6710aee7e7dff3a4352eb7526968` (V1-F1) |
| Protected checkout | `74f4e307…`, 49 dirty entries, untouched |

Created as a fresh worktree from exact V1-F1 on a new branch. The V1-F1 and
Q2 branches were not moved and received no commit.

---

## 2. Toolchain and provenance

| Tool | Version | Source |
|---|---|---|
| Node | `v24.13.1` | system |
| pnpm | `12.16.1` | exact `packageManager` pin |
| Rust | `1.91.0` (`f8297e351`) | rustup default |
| rustc target | `wasm32-unknown-emscripten` | installed |
| Emscripten `emcc` | `4.0.6` (`1ddaae4d…`) | user-owned emsdk (`~/.cache/logos-p014b1-r3/emsdk`) |
| Java | `27.0.1` | `JAVA_HOME` override (JDK 24+ needed for `--sun-misc-unsafe-memory-access=allow`) |
| Clojure CLI | `1.12.6.1673` | |
| shadow-cljs | `3.5.3` | repo `:dev` alias |

### 2.1 Untracked helpers (never committed)

These files exist only in the worktree and are listed in `.git/info/exclude`:

- `render-wasm/.q3-build-wrapper.sh` — sources `_build_env`/`_build_lock` and
  the user-owned emsdk instead of the hardcoded `/opt/emsdk`; no tracked
  script was edited.
- `frontend/scripts/e2e-server-q3.mjs` — identical static server but binds
  `127.0.0.1` instead of all interfaces.
- `frontend/playwright.q3.config.js` — extends the tracked config, swaps the
  webServer command to the loopback server.
- `frontend/playwright.q3-noweb.config.js` — extends the tracked config and
  disables the webServer spawn (server started manually).
- `frontend/.q3-repro.mjs` — one-off reproduction script.

### 2.2 Build environment adjustments

- The assets step calls `rsync`, but `~/.local/bin/rsync` on PATH is a broken
  Flatpak wrapper (`flatpak-spawn: command not found`). The real
  `/usr/bin/rsync` was put on PATH for that step. No tracked file changed.
- For the Clojure build, `JAVA_HOME` and the JDK 27 `bin` were placed before
  `/usr/bin` so `java` resolves to JDK 27, not the JDK 21 at `/usr/bin/java`.

---

## 3. Root cause: `$s-600`

### 3.1 Diagnosis

`frontend/src/app/main/ui/workspace/branches.scss:93` uses
`inline-size: deprecated.$s-600;`, but
`frontend/resources/styles/common/refactor/spacing.scss` never defined
`$s-600`. The build fails with `Undefined variable`.

- The spacing scale follows `$s-N: #{0.25 * (N/4)}rem`. `$s-580` is
  `#{0.25 * 145}rem` and `$s-612` is `#{0.25 * 153}rem`; `$s-600` is the
  missing entry between them.
- `$s-600` never existed in `spacing.scss` history. `branches.scss` (commits
  `d7a088321c`, then `1b9fae7f49`) introduced a dangling reference.
- `spacing.scss` is hand-maintained (no generator).
- `stylelint` does not catch undefined Sass variables; only the CSS asset
  build (`compileStyles`) does. That is why lint and ClojureScript tests
  passed while the browser build failed.

### 3.2 Fix

One line in `spacing.scss`, following the scale formula so the merge dialog
keeps its intended 600-unit width:

```
$s-600: #{0.25 * 150}rem;   // 37.5rem
```

Placed between `$s-580` and `$s-612`. No other source edited.

### 3.3 Reproduction before and after

- Before: a one-off `compileStyles()` call returned the build error
  `STYLES_FAIL: Undefined variable`.
- After: the build succeeds and `resources/public/css/main.css` is emitted
  (2.3 MB). The merge dialog resolves to `inline-size: 37.5rem`.

### 3.4 Regression test

`frontend/scripts/tests/scss-tokens.test.mjs` (new) compiles
`workspace/branches.scss` with `sass-embedded` and asserts the merge dialog
resolves to `inline-size: 37.5rem`. It is wired as the `test:scss-tokens`
script in `frontend/package.json`.

- Without the fix: test fails with `Undefined variable`.
- With the fix: test passes.

---

## 4. Full native build result

| Step | Command | Result |
|---|---|---|
| plugins-runtime | `pnpm install && pnpm run build` | ok |
| `@penpot/ui` | `pnpm run build` | ok |
| render-wasm | `BUILD_MODE=release .q3-build-wrapper.sh frontend` | ok, real wasm |
| assets | `pnpm run build:app:assets` | ok (css, templates, fonts, svg, translations, polyfills) |
| app main + worker | `pnpm run build:app:main` | 1169 files / 924 files, **0 warnings** |
| libs | `pnpm run build:app:libs` | 0 warnings, 0 errors |

### 4.1 WASM artifacts

- `resources/public/js/render-wasm.wasm` — 10.5 MB, valid wasm magic
  (`00 61 73 6d`).
- `resources/public/js/render-wasm.js` — 128 KB glue.
- `src/app/render_wasm/api/shared.js` — byte-identical to the Q2 build
  (`c7c365453ed71fe8f4f07fcb3e1e088e`), confirming reproducibility of the
  emitted namespace.
- App bundles present: `main.js`, `main-dashboard.js`, `main-auth.js`,
  `main-viewer.js`, `main-settings.js`, `main-workspace.js`, `render.js`,
  `worker/`.

### 4.2 Test suites

| Suite | Result |
|---|---|
| frontend ClojureScript `:test` | 1482 tests, 6231 assertions, 0 failures, 0 errors |
| frontend `:test` compile | 13 warnings, all in pre-existing `test/frontend_tests/plugins/*` files; none in Polygon/Star or `src/` |
| common `polygon-geometry-test` | 2 tests, 11 assertions, 0 failures |

---

## 5. Browser qualification (Playwright)

### 5.1 Loopback-only constraint

The tracked `scripts/e2e-server.js` calls `app.listen(port)` with no host,
which binds `0.0.0.0`. To keep the run on `127.0.0.1` only, an untracked
`scripts/e2e-server-q3.mjs` binds `127.0.0.1` explicitly. An untracked
Playwright config starts that server and keeps the base URL as `localhost`
(the specs wait for `ws://localhost:3000/ws/notifications`, and the app
derives that URL from `window.location`; `localhost` resolves to `127.0.0.1`
here, so traffic stays on loopback).

`ss -ltn` confirmed the listener on `127.0.0.1:3000` only during the run. The
manual server was stopped afterwards; the port is free.

### 5.2 Results

| Spec | Result |
|---|---|
| `User creates a polygon from the shapes flyout` | PASS (5.7 s) |
| `User creates a star from the shapes flyout with undo and redo` | PASS (7.1 s) |
| `toolbar.spec.js` full file | 7 passed, 1 skipped |

The single skip is the pre-existing `test.skip` on the path tool, not related
to Polygon/Star.

### 5.3 Not verified

Only the tests above ran. The rest of the Playwright suite (other specs,
other projects such as `ds` and `render-wasm`) is **NOT VERIFIED** in Q3.

---

## 6. Scope and non-actions

- No Docker, no deployment, no production build, no push, no merge.
- Frozen branches and the protected checkout were not modified.
- Tracked changes in this branch: `spacing.scss` (one token),
  `frontend/package.json` (one script), and the new `scripts/tests/` file.

---

## 7. Verdict

The `$s-600` defect is fixed and pinned by a regression test. The native
asset and app builds succeed, the ClojureScript and common suites pass, and
the Polygon/Star Playwright specs pass against a loopback-only server. The
Q2 NOT VERIFIED browser result is cleared for these two specs.
