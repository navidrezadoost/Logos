# LOGOS-V1-F2-T1 — Real Browser File-Card Keyboard Qualification

**Directive:** CTO / DEEPSEEK · Priority P1 · AUTHORIZED — mocked-RPC browser
qualification only. No Docker, push, merge, deploy, live, or protected-checkout
change.

**Inputs (frozen):**
- F2 candidate: `fd96990cff57292c61b64db9ffb2ef2ee859dd7b` — `:bug: Activate file
  cards on Space and stop swallowing keys`.
- Independent F2 reviewer HEAD: `529c818d0279ac6c4ce8a188091603498d4749aa`.
- Q3: `e2d728f66d339e37b1b4e8c2ee5ba028e10c4846` — `:bug: Define the missing
  $s-600 spacing token`.

**Outcome in one line:** The compiled File Explorer dashboard, served as the
production build and driven by real Playwright keyboard events, activates a
file card on **Enter and Space exactly once**, lets **Tab and Escape** keep
their defaults, runs **Shift+Arrow** range selection without navigating, and
does not scroll or trap focus. The identical spec on the pre-F2 (Q3) build
fails **Space** and its `preventDefault`; every other check behaves the same.
**8/8 pass after F2, 6/8 before.**

---

## 1. Worktree, lineage and commit

| Field | Value |
|---|---|
| Work branch | `logos/v1-f2-t1-browser-qualification` |
| Worktree | `/home/navidrezadoost/logos-wt/v1-f2-t1-browser-qualification` |
| Base commit | `a7d5df4e5c5399db57bc29c1f4d1f47dab879507` |
| Source label | `v1-f2-t1-source-a7d5df4e5c` (annotated ref to the base) |
| Before label | `v1-f2-t1-before-e2d728f66d` (annotated ref to Q3) |

The worktree is fresh, created with
`git worktree add -b logos/v1-f2-t1-browser-qualification <path> v1-f2-t1-source-a7d5df4e5c`.

### 1.1 Why `a7d5df4e5c` is the correct F2-on-Q3 base

The directive names `fd96990cff` (F2) and asks for Q3 plus the F2 correction.
`fd96990cff` sits on a different lineage: compared to Q3 it *removes* the Q3
`$s-600` token, the Polygon/Star tool and the Q3 report. `a7d5df4e5c` is the
F2 commit applied on top of Q3. The two commits produce a **byte-identical**
`grid.cljs`:

```
sha256(fd96990cff:frontend/src/app/main/ui/dashboard/grid.cljs)
  = c245a0d3d09d32267e5b3beaa7e0d4f6c2813086c55f6fa6bbf2c21f31523617
sha256(a7d5df4e5c:frontend/src/app/main/ui/dashboard/grid.cljs)
  = c245a0d3d09d32267e5b3beaa7e0d4f6c2813086c55f6fa6bbf2c21f31523617
```

So `a7d5df4e5c` is Q3 + the exact F2 correction. Using it as the base keeps the
Q3 SCSS repair (needed for the CSS build) and the F2 fix together, which is the
linear history the directive asks for. This report does not create a new
commit on `fd96990cff`.

---

## 2. What was actually rendered and driven

### 2.1 Real component, real build

- The dashboard is the **compiled** `app.main.ui.dashboard.grid` component from
  a `shadow-cljs release main` build of this tree, served by
  `frontend/playwright/f2t1-server.mjs`.
- Build result: **`1169 files, 913 compiled, 0 warnings`**. The emitted
  `resources/public/js/main-dashboard.js` (single bundle, 739 KB) carries the
  post-F2 handler: `space_QMARK_` occurs **once** in the AFTER bundle and
  **zero** times in the Q3 bundle.
- The keyboard handler is **not** copied into JavaScript. The test presses
  real keys on the real compiled React component. The handler runs inside the
  page exactly as it ships.

### 2.2 Real keyboard events

Every check uses Playwright input, not a JS re-implementation:
`card.press("Enter")`, `card.press("Space")`, `page.keyboard.press("Tab")`,
`card.press("Escape")`, `page.keyboard.press("Shift+ArrowDown")`. F2T1-07
dispatches one synthetic `KeyboardEvent("keydown", {key:" "})` **on the card**
to read `defaultPrevented` from the same event object; that is a real DOM event
delivered through the component's `onKeyDown`, not a call to handler code.

### 2.3 Mocked RPC — clearly labelled

This run fakes backend traffic with the repo's existing `DashboardPage`
fixtures plus three bootstrap RPCs. It is **mocked-RPC browser evidence**, not
real authenticated backend acceptance. See §7 for exactly what that excludes.

---

## 3. Browser infrastructure reused and added

The run reuses the repo's Playwright harness:
`DashboardPage` POM, `BaseWebSocketPage`/`MockWebSocketHelper`,
`playwright/data/**` fixtures, and `page.route` RPC interception (the same
mechanism as `logos-native-dashboard-cleanup-acceptance.spec.js`).

Files added in this worktree (not in the product):

| File | Purpose |
|---|---|
| `frontend/playwright/f2t1-server.mjs` | Static server for a built `resources/public`; synthesizes `js/config.js` so boot does not depend on the asset step. Binds `127.0.0.1` only. |
| `frontend/playwright/f2t1-keyboard.config.js` | Dedicated headless-Chromium config, `testMatch: f2t1-*.spec.js`, `baseURL 127.0.0.1:3000`. |
| `frontend/playwright/ui/specs/f2t1-file-card-keyboard.spec.js` | The 8 keyboard checks. |

The tracked `logos-native.config.js` was not used: it requires a live
authenticated session and headed mode, which this directive forbids.

---

## 4. Environment and build notes

| Tool | Version |
|---|---|
| Node | `24.13.1` |
| Playwright | `1.63.0` (Chromium 1234) |
| Clojure CLI | `1.12.6.1673` |
| Java | `27.0.1` (`/usr/lib/jvm/java-27-openjdk`) |
| shadow-cljs | `3.5.3` |

Build adjustments, all outside tracked source:

- `frontend/deps.edn` hard-codes `--sun-misc-unsafe-memory-access=allow`,
  a JDK 24+ flag. Under JDK 21 the JVM refuses to start. The compile ran with
  `JAVA_HOME=/usr/lib/jvm/java-27-openjdk` first on `PATH`. No tracked file
  changed.
- `build-app-assets.js` calls `rsync`; `~/.local/bin/rsync` here is a broken
  Flatpak wrapper (`flatpak-spawn: command not found`). That step fails after
  it writes `css/main.css`. Static assets that step produces
  (`css/ui.css`, `js/libs.js`, translation bundles, fonts, `js/worker/`,
  `index.html`) were copied from already-built trees. These are view assets,
  not the grid logic under test; `main-dashboard.js` was built fresh **in this
  tree**.
- The HTTP proxy (`http_proxy=127.0.0.1:8080`) intercepts loopback and returned
  503. The run clears `no_proxy`/`NO_PROXY` for `127.0.0.1` and checks the
  served bundle each time to confirm the right build is under the browser.

Six earlier compile attempts that failed on a missing generated
`src/app/render_wasm/api/shared.js` (a `render-wasm` shim) are recorded only to
explain the retries; the final build is clean at 0 warnings.

---

## 5. Check matrix (identical spec, AFTER vs BEFORE)

`FILE` = `New File 1` card from `get-project-files.json`, Aurora appearance flag
on so the grid card is `role="button" tabindex="0"`.

| # | Check | What is asserted | AFTER (`a7d5df4e`) | BEFORE (Q3 `e2d728f`) |
|---|---|---|---|---|
| 01 | Focus reachable | `role=button`, `aria-label=New File 1`, `tabindex=0`; programmatic focus lands on card; Tab from body reaches an interactive element | PASS | PASS |
| 02 | Enter activates once | URL → `screen=workspace&file-id=…`; `get-file` RPC count **= 1** | PASS (`get-file`=1) | PASS (`get-file`=1) |
| 03 | **Space activates once** | URL → workspace; `get-file` count **= 1** | **PASS** (`get-file`=1) | **FAIL** (timeout, no navigation) |
| 04 | Tab moves focus off the card | After one Tab, active element is not the card | PASS | PASS |
| 05 | Escape does not activate | URL unchanged, `get-file`=0, still on dashboard | PASS | PASS |
| 06 | Shift+Arrow selects, no nav | URL unchanged, `get-file`=0, card gains `is-selected` | PASS | PASS |
| 07 | **Space default prevented, no scroll** | `keydown` `defaultPrevented=true`; scroll unchanged | **PASS** (`prevented=true`) | **FAIL** (`prevented=false`) |
| 08 | No focus trap | Six Tabs escape the card (card → Button → Body → Search → …) | PASS | PASS |

**Totals:** AFTER **8 passed / 8**; BEFORE **6 passed / 8** (03 and 07 fail).
Both runs use the same spec file and the same `F2T1_SERIAL=0` mode so a known
failure does not hide the others.

### 5.1 The failure mechanism on BEFORE (from the Q3 bundle)

The pre-F2 handler, read from the served `main-dashboard.js`:

```js
function (event) {
  stop_propagation(event);                 // unconditional
  (truth_(enter_QMARK_(event))) && navigate(event);  // Space (" ") never matches
  (event.shiftKey && arrow) && select(event);
}
```

- `space?` is `(is-key? " ")`, comparing `event.key === " "`. The pre-F2 code
  only branches on `enter?`, so **Space does nothing** and the keydown default
  is **not** cancelled (`prevented=false`). That is exactly checks 03 and 07.
- The post-F2 handler guards on `(or (kbd/enter? event) (kbd/space? event))`
  and calls `dom/prevent-default` only there, so both activation keys cancel
  the native scroll and open the file once.

### 5.2 Correction to the earlier F2 report

`docs/reports/v1/LOGOS-V1-F2-FILE-EXPLORER-QUALIFICATION.md` says the old
blanket `stop-propagation` **swallowed Tab and Escape**. The browser run does
not support that. `stopPropagation` stops React's bubbling handler; it does
**not** cancel the browser's default Tab focus move, and the card never called
`preventDefault` on Tab or Escape. Checks 04 and 08 (Tab) and 05 (Escape) pass
on **both** builds. The real, reproducible pre-F2 defect is **Space**: no
activation and no `preventDefault`. The F2 fix is correct and needed; the
sentence about Tab/Escape is overstated. This report records the measured
behaviour, not the claim.

---

## 6. Evidence

All under `f2t1-evidence/` in this worktree (kept out of git; summarized here):

- `f2t1-evidence/MANIFEST.json` — build identities and totals for both runs.
- `f2t1-evidence/after/after-f2-0N-*.json` — per-check AFTER evidence, e.g.
  `after-f2-02-enter.json` (`getFileCalls: 1`),
  `after-f2-03-space.json` (`outcome: "opened"`, `getFileCalls: 1`),
  `after-f2-07-scroll.json` (`spaceDefaultPrevented: true`,
  `unchanged: true`).
- `f2t1-evidence/before/before-q3-0N-*.json` — passing BEFORE checks, plus
  `before-q3-03-space-FAILED.json` and `before-q3-07-space-FAILED.json` which
  record the failure outcome and the `defaultPrevented: false` reading.

### 6.1 Build identity under the browser

| Run | Tree HEAD | `grid.cljs` sha256 | `main-dashboard.js` sha256 | `space_QMARK_` |
|---|---|---|---|---|
| AFTER | `a7d5df4e5c…` | `c245a0d3…` (= F2 `fd96990cff`) | `2091698841e30aa…c374877` | 1 |
| BEFORE | `e2d728f66d…` | `6400054784b7ca…bd4496` | `2001e833df8cec…0132cd` | 0 |

The served `main-dashboard.js` grep was re-checked before each run, so the
label "AFTER" or "BEFORE" matches the bundle the browser loaded.

---

## 7. Mocked-RPC vs real authenticated backend

**This is mocked-RPC browser evidence.** The browser renders the real compiled
dashboard, but the backend is faked with Playwright routes:

- `get-profile`, `get-teams`, `get-projects`, `get-project-files`,
  `get-font-variants`, `get-team-*`, thumbnails — `DashboardPage` fixtures.
- `get-environment-data`, `check-nitrate-sso`, `push-audit-events` — small
  empty responses added in the spec to make boot deterministic.
- `get-file` — counted and answered with a placeholder body.

Not covered by this evidence (remains **NOT VERIFIED**):

- **Real authenticated backend acceptance** with a live session, database,
  worker, and websocket (the `logos-native.config.js` path).
- Real permission gating (`can-edit`, `can-restore`) with a real profile.
- Real `get-file` success and a rendered workspace document after activation.
  This report proves *navigation is attempted exactly once*, not that the
  workspace then loads a real file.
- Non-grid layouts (list view) and the non-Aurora card variant.
- Real click activation (the directive scopes this to keyboard).

---

## 8. Limitations

- **Not a roving-focus model.** The card under test is the single Aurora grid
  card with `tabindex="0"`. Arrow-key focus movement between cards does not
  exist yet (the F2 report tracks it as follow-up). Check 06 confirms
  Shift+Arrow selects the focused card, not that arrows move focus.
- **Single-bundle build path.** The POST assets step (`build:app:assets`) could
  not run to completion here because of the broken local `rsync`. The JS under
  test was compiled in this tree; the CSS and view assets came from built
  trees. This does not affect the keyboard logic, but a fully clean
  asset rebuild was **NOT VERIFIED** in this worktree.
- **`get-environment-data`, `check-nitrate-sso`, `push-audit-events` are
  mocked** so the dashboard boots reproducibly; their real responses are not
  exercised.
- **Headless Chromium only.** No Firefox/WebKit run.
- **Exact-once** is measured by the count of the `get-file` RPC plus a URL
  change. A double activation that produced identical, deduplicated navigation
  would not be distinguished from one; the URL search-param change makes a
  second activation observable, so this is a strong but not absolute signal.

---

## 9. Scope and non-actions

- No Docker, push, merge, deploy, or live run.
- No modification of the protected checkout, its dirty entries, or its
  `git origin`. Commits stay on `logos/v1-f2-t1-browser-qualification` only.
- No change to the product source. The only tracked addition is this report;
  the spec, server, and config are test infrastructure under `frontend/playwright/`.
- No unrelated dashboard rewrite.

---

## 10. Verdict

For the compiled File Explorer dashboard in a real browser:

- Enter and Space each open the file **exactly once**.
- Tab and Escape keep their native behavior; focus is **not trapped**.
- Shift+Arrow selects without navigating; activation keys **do not scroll**.
- The pre-F2 build fails only on **Space** (activation and default
  prevention); every other check matches.

This qualifies the F2 correction at the keyboard-contract level in a browser.
Real authenticated backend acceptance remains a separate, still-required step.
