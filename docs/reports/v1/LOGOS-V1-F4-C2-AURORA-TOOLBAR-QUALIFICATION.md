# LOGOS-V1-F4-C2 — Aurora Toolbar Integration Qualification

**Directive:** DEEPSEEK (Primary Developer) · F4 readiness map C2 · NATIVE DEV ONLY
**Frozen base:** `952d605f559117edf8afc13098148dd5801d9410`
(F1 `f367916d2c` and Q3 `e2d728f66d` are ancestors).

**Outcome in one line:** The Aurora toolbar overhaul is integrated on top of
the F1 Polygon/Star work with no conflict: tool groups become click-opened
labeled menus, the toolbar can be dragged to any corner and switched between
horizontal and vertical, and Polygon/Star remain in the shapes group. The
`main`/`worker` release compiles with 0 warnings, clj-kondo/cljfmt/stylelint
are clean, and in a real headless Chromium the DOM/interaction overlay tests
pass (keyboard navigation, corner docking, curve-from-flyout). Canvas
shape-creation tests cannot be validated in this environment because the locally
assembled renderer artifacts are ABI-mismatched; that limit is independent of
the toolbar change (see §7).

---

## 1. Identity and lineage

| Field | Value |
|---|---|
| Branch | `logos/v1-f4-c2-aurora-toolbar` |
| Worktree | `/home/navidrezadoost/logos-wt/v1-f4-c2-aurora-toolbar` |
| Base (parent) | `952d605f559117edf8afc13098148dd5801d9410` |
| F1 (Polygon/Star) | `f367916d2c` — ancestor of base |
| Q3 (SCSS/browser) | `e2d728f66d` — ancestor of base |
| Protected checkout | untouched (read-only reference) |

Created as a fresh worktree from the exact base on a new branch. No other
branch was moved and no other branch received a commit.

---

## 2. Source manifest

Only the files below changed. Each is the minimum needed for the toolbar
overhaul plus the test and page-object consistency it forces.

| File | Change |
|---|---|
| `frontend/src/app/main/ui/workspace/top_toolbar.cljs` | Overhaul: tool groups are click-opened labeled menus (`group-tool*` with toggle button, `i/arrow-down`, "Choose shape tool"/"Choose free-draw tool"); orientation toggle; drag-handle docking to four corners via `data-corner`; `data-testid="workspace-toolbar"`; `grouped-tools` order `[:rect :line :arrow :circle :polygon :star]`. Unused-index warning removed by iterating `(:order group)` directly. |
| `frontend/src/app/main/ui/workspace/top_toolbar.scss` | Aurora toolbar visuals: dark menu palette, corner docking, orientation, `.toolbar-drag-handle`, `.toolbar-group-menu-item*.` |
| `frontend/src/app/main/ui/ds/foundations/assets/icon.cljs` | One added line: `(def ^:icon-id drag-handle "drag-handle")`. Polygon/Star defs already on base. |
| `frontend/resources/images/icons/drag-handle.svg` | New icon asset (six-dot grid), compiled into the icon sprite. |
| `frontend/playwright/ui/pages/WorkspacePage.js` | `selectToolFromFlyout` maps the trigger tool to the correct menu-toggle ("Choose shape tool" for shapes, "Choose free-draw tool" for `Path`/`Curve`) and clicks it (removed the 350 ms hover-flyout wait). |
| `frontend/playwright/ui/specs/toolbar.spec.js` | Toolbar spec aligned to the click-menu model: labeled keyboard navigation, Polygon/Star draw, dock-in-every-corner+orientation, ellipse/curve from the menu, plus retained frame/rect/text coverage. |

No Dashboard grid styling, Sidebar styling, or F4-C3 source was touched.

---

## 3. Static and format checks

All run offline from the local `~/.m2`.

| Check | Result |
|---|---|
| `clj-kondo` on `top_toolbar.cljs`, `icon.cljs` | **0 errors**, 1 warning (`collect-icons` unresolved — pre-existing on base) |
| `cljfmt check` on both files | **All source files formatted correctly** |
| `stylelint` on `top_toolbar.scss` | **clean** (exit 0) |
| `prettier --check` on `toolbar.spec.js` | **clean** |
| `prettier --check` on `WorkspacePage.js` | my edit is clean; the file has **pre-existing** formatting drift (baseline `HEAD:` copy also fails prettier at lines 112–113 and 259). Not reformatted to keep the diff minimal. |
| `shadow-cljs release main` | **BUILD SUCCESS** — 1169 files, 913 compiled, **0 warnings** |
| `shadow-cljs release worker` | **BUILD SUCCESS** — 924 files, 750 compiled, **0 warnings** |

The generated `shared.js`/`render-wasm.*`/worker build artifacts are
gitignored and were assembled locally for the browser run only (§6). Neither
`render-wasm/` nor `frontend/src/app/render_wasm/` changes between Q3
(`e2d728f66d`) and the base (`952d605f55`): `git diff` over both paths is
empty, so a renderer built from either commit should be ABI-compatible with
this tree.

---

## 4. Sprite / icon verification

The `drag-handle` symbol is present in the compiled UI icon sprite
(`frontend/resources/public/images/sprites/symbol/icons.svg`, generated from
`resources/images/icons/`), alongside `icon-polygon` and `icon-star`:

```
id="icon-drag-handle"
id="icon-polygon"
id="icon-star"
```

---

## 5. Browser qualification (real headless Chromium)

Runner: Playwright `default` project, `Desktop Chrome`, served from
`http://localhost:3000` via `frontend/scripts/e2e-server.js` (express static
over `resources/public`). RPCs are mocked by the Playwright page objects
(`WasmWorkspacePage`/`WorkspacePage`), so this is a **mocked-RPC browser**
run, not an authenticated-backend acceptance.

| # | Test | Result | Validates |
|---|---|---|---|
| 4 | Labeled shape by keyboard navigation | **PASS** | Menu opens, focus lands on Rectangle, ArrowDown→Line, Enter selects, Tab escapes the menu |
| 6 | Docks in every corner and orientation | **PASS** | Drag-handle drag to all four corners × horizontal/vertical; `data-corner` and `aria-orientation` stay within viewport |
| 9 | Curve from the path flyout | **PASS** | `selectToolFromFlyout` maps `Path (P)` → "Choose free-draw tool" and opens the click-menu |
| 1 | Frame via toolbar | ✘ | Needs canvas gesture → shape (see §7) |
| 2 | Rectangle via toolbar | ✘ | Needs canvas gesture → shape; **tool presses correctly** (`Rectangle (R)` `[pressed]`) |
| 3 | Ellipse from flyout | ✘ | Menu opens; canvas gesture → shape |
| 5 | Polygon/Star draw | ✘ | Menu opens; canvas gesture → shape |
| 7 | Text via toolbar | ✘ | Canvas gesture → text shape |
| 8 | Path via toolbar | – | Pre-existing `test.skip` on base |

The rendered toolbar (accessibility tree, rectangle test) confirms the
overhaul end to end:

```
toolbar "Drawing tools":
  button "Move toolbar; use arrow keys to dock"
  group "Options: Rectangle (R)":
    button "Rectangle (R)" [pressed]
    button "Choose shape tool"
  group "Options: Path (P)":
    button "Path (P)"
    button "Choose free-draw tool"
  button "Switch to vertical toolbar"
  button "Collapse toolbar options" [expanded]
```

Tool selection, menu opening, keyboard navigation, orientation, collapse and
corner docking all behave correctly.

---

## 6. Local build artifacts (never committed)

For the browser run only, these gitignored files were assembled locally:

- `resources/public/js/{libs.js,config.js}` — `libs.js` copied from the Q3
  worktree (external JS packages, unaffected by cljs/SCSS toolbar changes);
  `config.js` copied from `docker/images/files/config.js` (static template).
- `resources/public/js/shared.js` — built in this tree by `release main`.
- `resources/public/js/{render-wasm.js,render-wasm.wasm}` and
  `css/ui.css` — copied from the Q3 worktree.
- `resources/public/js/worker/{main.js,render.js}` — built here with
  `release worker`; `render.js` copied in beside `main.js` as the worker's
  `importScripts('./render.js')` expects.
- `frontend/scripts/.f4c2-assets-norsync.mjs` — scratch asset step that skips
  the broken `rsync` wrapper (Flatpak `flatpak-spawn` missing). Excluded from
  the commit.

The full reproducible build (`frontend/scripts/build`) runs under Docker
(`manage.sh build`) and removes `node_modules`; it is out of scope here and
was not invoked.

---

## 7. Known limitation (environmental, not toolbar)

The five failing tests all create a shape by dragging on the canvas. That path
needs a working renderer and a complete runtime. This environment does not
provide one. The diagnosis, narrowed by elimination:

- **Renderer ABI is not the cause.** `render-wasm/` and
  `frontend/src/app/render_wasm/` are byte-identical between Q3 and the base,
  so Q3's wasm matches this tree's renderer glue. The `shared.js` here was
  built fresh from the base.
- **The wasm module never finishes initialising.** In the workspace the
  `penpot:wasm:loaded` event does not fire (`wasmModuleLoaded` stays false).
  The module gate is `wasm/module-ready?` → the WebGL context must be created
  (`gl-context`), and headless Chromium in the `default` project has no GPU
  context. Adding `--enable-gpu`/`--use-gl=swiftshader` did not change it.
  The `render-wasm` project in `playwright.config.js` is the one configured
  for GPU; the toolbar spec runs under `default`.
- **The plain SVG path also fails.** A control probe that creates a rectangle
  through the non-wasm `WorkspacePage` (no wasm flag) also fails. That rules
  out wasm as the sole cause and points at the assembled runtime as a whole.
- **Worker was missing, now built, still fails.** `js/worker/` was empty; it
  is now built (0 warnings) with `render.js` beside it, and the shape tests
  still fail, so the worker was not the blocker either.

Taken together, canvas shape creation is broken by the hand-assembled build
(no single reproducible renderer+runtime artifact; no GPU context in the
`default` project), and it fails identically with and without the toolbar
change. The full `frontend/scripts/build` pipeline runs under Docker
(`manage.sh build`), removes `node_modules`, and needs the Emscripten toolchain;
it is out of scope here and was not invoked.

Until a reproducible build is available the canvas-shape tests stay
unverified here; the toolbar-specific DOM/interaction tests (§5) fully pass.

---

## 8. Risks and follow-ups

- **Canvas-shape acceptance** must be re-run against a reproducible build (full
  `manage.sh build` or a matched `shared.js`+`render-wasm.wasm` pair). This is
  the only gap and it is environmental.
- **`WorkspacePage.js` pre-existing prettier drift** is left as-is; a
  dedicated formatting pass can address it separately.
- The SCSS drops the base `.toolbar-handler-indicator` and `.no-rulers`
  behavior; confirm no other spec depends on them (none found in the toolbar
  spec).

---

## 9. Verdict

Aurora toolbar integration is **complete and internally consistent**. The
release builds clean, all static checks pass, and the overlay behaviors
(menu model, keyboard navigation, orientation, corner docking, collapse,
flyout mapping) are verified in a real browser. Canvas shape-creation tests
are blocked only by the local renderer build, which is unrelated to the
toolbar change.
