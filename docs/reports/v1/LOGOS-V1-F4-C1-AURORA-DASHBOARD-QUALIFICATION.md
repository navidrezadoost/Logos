# LOGOS-V1-F4-C1 — Aurora Dashboard Feature Candidate Qualification

Status: AUTHOR DELIVERY ONLY. Isolated candidate, no integration, no push.

## 1. Scope

This report qualifies a three-file isolated feature candidate for the Aurora
dashboard styling, cut from the protected checkout's dirty working tree and
applied to a clean worktree based on the Q3 commit. It does not integrate the
Aurora dashboard into any branch. It does not touch Polygon/Star geometry,
the toolbar, `WorkspacePage`, the sidebar, or the Slate-Blue theme.

## 2. Provenance

### Candidate parent commit

- Parent (worktree base): `e2d728f66d339e37b1b4e8c2ee5ba028e10c4846`
  (`logos/v1-q3-scss-browser-qualification`)
- That parent's own parent is V1-F1 `f367916d2c6a6710aee7e7dff3a4352eb7526968`,
  whose parent is the protected checkout HEAD
  `74f4e307977f132f3b06fa011bd5abe4c92281b9`.

### Candidate commit

- Candidate SHA: the delivery commit on branch
  `logos/v1-f4-c1-aurora-dashboard` (self-referential SHA intentionally not
  embedded; read it with `git rev-parse` on the branch).
- Base for the candidate: `e2d728f66d` (unchanged).

### File manifest (exactly three files)

| Path | State | Source SHA-256 (pre-transfer = post-transfer) |
|------|-------|-----------------------------------------------|
| `frontend/src/app/main/ui/dashboard/grid.scss` | modified | `d39812cfef5bd34dbecf2b29a61e178d1b1058d06c016c54e82bdd153874d5f7` |
| `frontend/src/app/main/ui/dashboard/placeholder.scss` | modified | `5640a79aaa3bb6cf6b7fa2e3b3abba5ff9611bbf43d247a8e574737eaeeccc20` |
| `frontend/playwright/ui/specs/dashboard-libraries-visual.spec.js` | new | `5e51df3c72c4209cd551631a68a22a40a7c5d4f54ca2c6aa2c29e4b8ce08f15e` |

Base blobs at the parent commit:

- `grid.scss`: `e2ade811e20de28d6551d391bafc3066b590f0d9`
- `placeholder.scss`: `41cd29d4d73382a89645a184992df2114c3046e9`
- `dashboard-libraries-visual.spec.js`: absent (net new)

The source hashes taken from the protected checkout before the copy match the
hashes of the files in the candidate worktree exactly. The transfer was
byte-identical.

## 3. Source isolation evidence

### Dependency inspection

Both SCSS modules depend only on base partials:

- `grid.scss` uses `ds/_borders`, `ds/_sizes`, `ds/_utils`, `ds/spacing`,
  `ds/typography`, `ds/z-index`.
- `placeholder.scss` uses `refactor/common-refactor`, `./grid.scss`, and
  `ds/typography`.

All of these exist in the base. No new SCSS partial is required. The sibling
`search.scss` Aurora rules come from the base, not from this candidate.

The new spec imports only the base `DashboardPage` page object and reads
tracked fixtures under `frontend/playwright/data/`
(`dashboard/get-all-projects.json`,
`logged-in-user/get-teams-role-viewer.json`,
`dashboard/get-team-shared-files-10142.json`,
`dashboard/get-shared-files-empty.json`,
`workspace/get-team-shared-files-14214.json`). No additional source file was
needed.

### Source-level scoping

Every added rule in `grid.scss` and `placeholder.scss` is Aurora-gated, either
through `body.default [data-logos-appearance="aurora"]` or
`[data-logos-appearance="aurora"]`. Nested selectors
(`.project-thumbnail.library-item`, `&:not(:first-child)`,
`[class*="icon-button"]`, `:global([class*="text-wrapper"])`,
`.empty-project-card-title`, `@media (width <= 720px)`) sit inside
Aurora-gated parents and therefore inherit the gate.

## 4. Native build results

Build environment: JDK 27, node 24, pnpm, Rust, emcc from the pinned emsdk.

| Step | Result | Notes |
|------|--------|-------|
| `pnpm install --ignore-scripts` | pass | |
| `@penpot/ui` build + `ui.css` copy | pass | prerequisite |
| plugins-runtime build | pass | |
| render-wasm build (`.q3-build-wrapper.sh`) | pass | pinned emsdk |
| `build:app:assets` | pass | compiles `main.css` |
| `build:app:main` | pass | 913 files, 0 warnings; worker 0 warnings |
| `build:app:libs` | pass | 0 warnings |

Note. The CSS additions only reach `resources/public/css/main.css` through
`build:app:assets` (`compileStyles` -> `compileSassAll`, which walks every
`src/**/*.scss` and concatenates them). A stale earlier build can hide the
change; the decisive run rebuilt assets from the candidate sources and the
result was measured (section 5).

### CSS scoping proof

- Base CSS rebuilt from the stashed (pre-candidate) sources:
  `2,299,572` bytes.
- Candidate CSS rebuilt from the candidate sources: `2,330,331` bytes.
- Diff: `702` added lines, `0` removed, `0` changed. The change is purely
  additive.
- Added selectors whose text is not Aurora-gated: exactly **one**, the
  `@media (width <= 720px)` wrapper, and every rule inside that block is
  Aurora-gated.
- Added `dashboard_grid` selectors whose text is not Aurora-gated: **0**.

The compiled additions render as, for example:

```
body.default [data-logos-appearance=aurora]
  .main_ui_dashboard_placeholder__empty-project-card {
    ... transition: background-color 120ms ease, border-color 120ms ease;
}
@media (width <= 720px) {
  body.default [data-logos-appearance=aurora]
    .main_ui_dashboard_placeholder__empty-placeholder-libraries { ... }
}
```

No unscoped rule leaks into the non-Aurora path.

## 5. Automated test results

| Test | Result |
|------|--------|
| `pnpm run test:scss-tokens` | 1 pass, 0 fail |
| CLJS frontend suite (`node target/tests/test.js`) | 1482 tests, 6231 assertions, 0 failures, 0 errors |
| Playwright `dashboard-libraries-visual.spec.js` (4 tests) | 4 passed |

The CLJS test build emitted pre-existing `:fn-arity` and `:infer-warning`
warnings from the test mocks; they are unrelated to this CSS-only change and
are not present in the production build.

## 6. Browser-test results (isolated loopback)

Setup. The spec mocks every RPC client-side, so it needs only the static
server. The run used a loopback-only server (`127.0.0.1:3000`) and a
no-webServer Playwright config, both copied from the Q3 helpers and kept out
of source control (git-ignored).

Evidence captured:

- Responsive viewports 1600, 1280, 960, 720, 390: card, preview, and info
  bounds; Aurora surface `rgb(42, 47, 88)`; foreground `rgb(247, 248, 255)`;
  contrast `12.05`; title weight `600`; ellipsis overflow; no viewport
  overflow.
- Hover state: background `rgb(46, 50, 92)`, border `rgb(195, 204, 233)`.
- Focus state: solid outline `rgb(195, 204, 233)`, 32x32 target.
- Selected state: background `rgb(42, 47, 88)`, border
  `rgb(195, 204, 233)`, inset shadow.
- Aurora-off (attribute removed): card background transparent, title white.
- Light-theme isolation: with the attribute off and body class `light`, the
  card keeps the Aurora-off background and the title is not Aurora white.

This confirms the Aurora styling applies only when the Aurora attribute is
present and does not leak into the default or light themes.

## 7. Aurora / non-Aurora styling checks

- Aurora on: the new surface, border, hover, focus, and selected rules apply
  (evidence in section 6).
- Aurora off: the card falls back to the base presentation (transparent card,
  default title color).
- Default and light themes: unchanged; the light-theme isolation check shows
  the Aurora colors do not bleed.

## 8. Remaining dependencies

- None inside the candidate for compile or test. The three files are
  self-contained on top of the Q3 parent.
- This parent already contains V1-F1 (Polygon/Star) and Q3 (the `$s-600`
  spacing token). The candidate does not depend on those changes for its own
  behavior, but they are present in the base used here.
- Long-term integration into the protected checkout is out of scope for this
  candidate and is governed by the F3-P1 integration-readiness split
  (candidate C1 = dashboard CSS + libraries spec).

## 9. Protected checkout unchanged

The protected checkout at `74f4e307977f132f3b06fa011bd5abe4c92281b9` was only
read. Its HEAD and its 49 dirty entries were not modified. See the final
verification in the delivery message.

## 10. What this candidate is not

- Not a full Aurora integration.
- No Polygon/Star geometry, toolbar, `WorkspacePage`, sidebar, or Slate-Blue
  changes.
- No push, merge, rebase, deploy, or Docker step.
- The shared `.git/info/exclude` was not modified.
