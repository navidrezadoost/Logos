# LOGOS V1-F4-C3 — Aurora Sidebar / Slate-Blue Integration

Status: AUTHOR PASS. Ready for independent Deepseek review.
Scope: the C3 Slate-Blue inspector slice from the F3 readiness map.

## 1. Identity

- Baseline: `952d605f559117edf8afc13098148dd5801d9410`
  (`:sparkles: Test Star geometry against the production code`)
- Candidate: `2d90d3dab6a54c437c019de5cf4efcf759b8e278`
  (branch `logos/v1-f4-c3-slate-blue`, worktree
  `~/logos-wt/logos-v1-f4-c3-slate-blue`)
- Protected checkout `74f4e307` and its 49 dirty entries were not touched.
- Source ported read-only from the protected snapshot:
  `sidebar.cljs` (+2), `sidebar.scss` (+1),
  `slate_blue.scss` (sha256 `b2b3b39e…48dba7`),
  `slate-blue-inspector.spec.js` (sha256 `6ed824bb…e3e326`).

## 2. Scope manifest

| Path | Change |
| --- | --- |
| `frontend/src/app/main/ui/workspace/sidebar.cljs` | +2: `data-logos-skin="slate-blue"` on the right inspector unless Comments or History layout |
| `frontend/src/app/main/ui/workspace/sidebar.scss` | +1: `@use "workspace/sidebar/slate_blue"` |
| `frontend/resources/styles/workspace/sidebar/_slate_blue.scss` | new: 491-line opt-in skin, unchanged from the snapshot |
| `frontend/playwright/ui/specs/slate-blue-inspector.spec.js` | new: browser qualification (adapted, see §6) |
| `frontend/playwright/slate-blue.config.js` | new: dedicated Playwright config |
| `frontend/playwright/slate-blue-server.mjs` | new: loopback static server for the built bundle |
| `frontend/scripts/tests/slate-blue-skin.test.mjs` | new: CSS scope guard |
| `frontend/package.json` | +1 script `test:slate-blue-skin` |
| this report | evidence |

No Toolbar, Polygon/Star, Export, F4-C2 or F4-C1 file is touched.

## 3. Production changes

- The right inspector root carries `data-logos-skin="slate-blue"` for the
  Design/Prototype/Inspect layouts, and not for Comments or Document History.
- The skin remaps the existing design-system custom properties inside
  `[data-logos-skin="slate-blue"]` only, with a light-theme root under
  `body.light`. Dashboard, Libraries, canvas and the toolbar keep their theme.
- The skin is independent of `data-logos-appearance="aurora"`.

One deliberate deviation from the snapshot: the partial lives in
`resources/styles/workspace/sidebar/_slate_blue.scss`, not under `src/`.
`scripts/_helpers.js` compiles every `.scss` under `src/` and concatenates the
results, so a skin under `src/` would be emitted twice (standalone and through
the `@use`). The import path is unchanged.

## 4. Build evidence

```
pnpm run build:app:assets   # sass stage succeeded; later rsync step fails on
                            # this host (no rsync), unrelated to C3
pnpm run build:app:main     # release main+worker
```

- `resources/public/css/main.css`: 2,322,217 bytes.
- Compiled CSS contains one dark root and one light root; the accent
  `#0383ff` appears exactly twice, both scoped.
- Release build: `[:main] Build completed. (1169 files, 913 compiled, 0 warnings)`,
  `[:worker] Build completed. (924 files, 750 compiled, 0 warnings)`.
- `main-workspace.js` contains the `slate-blue` attribute value.

## 5. Test evidence (real execution)

Browser, real compiled bundle, mocked RPC fixtures
(`WasmWorkspacePage`), loopback server on `127.0.0.1:3000`:

```
SLATE_BLUE_BASE_URL=http://localhost:3000 \
PLAYWRIGHT_BROWSERS_PATH=~/.local/state/logos-penpot-native/playwright-browsers \
npx playwright test -c playwright/slate-blue.config.js
→ 2 passed (13.1s)
```

- Test 1: skin attribute present; `[data-logos-appearance="aurora"]` absent;
  dark and light before/after measurements; dark panel `rgb(36,36,40)`,
  tab rail `rgb(32,32,36)`, field `rgb(48,48,52)`, focus `#83c4ff`;
  light panel `rgb(244,244,252)`; no legacy accent
  (`rgb(126,255,245)` / `rgb(0,217,197)`) anywhere in the inspector;
  Aurora-on does not change the tokens.
- Test 2: Prototype/Inspect/Design tabs, width field, inspect code expand
  (changes `data-size`), color picker opens inside the viewport and closes on
  Escape, keyboard focus stays inside the inspector with the Slate-Blue focus
  ring (`rgb(131,196,255)`, 2px).

CSS scope guard:

```
node --test scripts/tests/slate-blue-skin.test.mjs
→ pass 5, fail 0
```

It compiles the real `sidebar.scss` with the app load paths and asserts the
import, the dark and light roots, that no skin token is defined outside the
scope, and the accent count.

Frontend unit suite (regression):

```
clojure -M:dev:shadow-cljs compile test
node target/tests/test.js
→ Ran 1488 tests containing 6295 assertions. 0 failures, 0 errors.
```

## 6. Adaptations to the ported spec

1. Evidence directory is `SLATE_BLUE_EVIDENCE_DIR` or
   `frontend/test-results/slate-blue-evidence` (gitignored) instead of
   `docs/design/evidence/…`, so screenshots are not committed.
2. The hardcoded `/usr/bin/google-chrome-stable` launch path is removed; the
   spec uses the Playwright Chromium build.
3. The mouse-drag resize step is replaced by an existence assertion. On this
   baseline `.resize-area` has no rule in `sidebar.scss`, so the handle has no
   layout box and cannot be dragged. This is pre-existing and outside C3.
4. The keyboard-focus step asserts focus stays inside the inspector with the
   skin focus ring; on this baseline Tab from the Design tab moves into the
   tab panel, not to the Prototype tab.

## 7. Limitations

- Mocked-RPC browser evidence only. No real session, backend or persistence.
- Screenshots are produced locally but not committed.
- Mouse-drag resizing of the right sidebar is NOT VERIFIED (see §6.3).
- The Comments and History layouts are excluded by the component condition but
  are not exercised by the browser spec.
- `build:app:assets` cannot complete on this host because `rsync` is missing;
  the sass stage and the release bundle build both succeed.

## 8. Integration dependencies

- Independent of F4-C1 (dashboard CSS), F4-C2 (toolbar), F1 (Polygon/Star),
  F2 (file-card keyboard) and F5 (export). No shared file.
- Requires Q3's `$s-600`, already present in the baseline.
- The only shared file with future work is `sidebar.cljs`; C3 adds one
  attribute and does not restructure the component.

## 9. Status

**AUTHOR PASS** — production change, focused CSS guard, browser qualification
and frontend regression suite all pass.

Independent Deepseek review requested for this candidate.
