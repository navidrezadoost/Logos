# Aurora R1-D1D2C File Explorer

- **Status:** final acceptance passed
- **Date:** November 28, 2026
- **Branch:** `logos/ui-aurora-r1d1d2c-file-explorer`
- **Base:** `0e3deaedb9eb0a3d6f6e2720354e33d459c2eb3d`

## Scope and preserved baseline

The original candidate was preserved before editing. Its three working-tree
hashes were:

| File                                                                      | Original SHA-256                                                   |
| ------------------------------------------------------------------------- | ------------------------------------------------------------------ |
| `frontend/src/app/main/ui/dashboard/files.scss`                           | `fe332634439ae5cb5054729c92df45e0294a2bf6c03d80783b699819d344004f` |
| `frontend/src/app/main/ui/dashboard/grid.scss`                            | `f7d516312581cface6219c3e7c002c39d90b6741144dad5be7a9f5a7e88f7beb` |
| `frontend/playwright/ui/specs/logos-native-file-cards-acceptance.spec.js` | `e56a727e76df07fd5a6e0b832a521659c9e6b2c77d5d943dd32b2e3bc8fd09ec` |

The original patch remains in the owner-only native evidence directory as
`aurora-r1d1d2c-original-candidate.patch` (SHA-256
`02dbf4375da7d80f9f57b3cfcf44b99f6ebf0745f5969ad5e0b7a4470de9f080`). No
backend, Workspace, route, data-model, or event-handler source changed.

## Changes

`files.scss` now scopes Aurora header and layout-toggle variables to the
Aurora dashboard root when it contains the File Explorer breadcrumb or the
Drafts title. The Drafts selector uses `[id="dashboard-drafts-title"]` so
CSS Modules do not rewrite the global DOM ID.

The shared selector root is:

```scss
:global(body.default)
  [data-logos-appearance="aurora"]:has(
    :is([data-logos-dashboard-page-breadcrumb], [id="dashboard-drafts-title"])
  )
```

`grid.scss` applies its shared `.grid-row.list-view` and `.list-item-row`
rules under that root. The file-card additions remain under
`:global(body.default) [data-logos-appearance="aurora"] .aurora-file-card`,
and the responsive gap rules target `.aurora-file-grid-row`.

`grid.scss` sets File Explorer grid gaps to 24px by default, 16px at widths
up to 960px, and 8px at widths up to 720px. It frames thumbnails at a 3:2
ratio with a 1px border and 6px radius. Selected cards have an inset selection
edge; keyboard focus retains a separate outer shadow and focus outline. File
and Drafts list rows use 8px gaps, with 16px block padding and a 48px minimum
row size. Shared list rules are scoped to the Aurora File Explorer or Drafts
page; they do not match the Projects or Libraries page roots.

The spacing tokens resolve to `--sp-xl: 20px`, `--sp-xxl: 24px`,
`--sp-l: 16px`, and `--sp-s: 8px`. The desktop rule uses
`gap: var(--sp-xxl)`, which matches the approved 24px design value. The
acceptance test resolves each token through a temporary grid probe and checks
the card-to-card and computed row/column gaps at all four viewports.

The production build's compiled CSS preserves the Drafts marker as the global
`[id=dashboard-drafts-title]` attribute selector. One emitted grid-list rule
is:

```css
body.default [data-logos-appearance=aurora]:has(:is([data-logos-dashboard-page-breadcrumb], [id=dashboard-drafts-title])) .main_ui_dashboard_grid__grid-row.main_ui_dashboard_grid__list-view
```

The browser acceptance also confirmed that the rendered title has the exact
`dashboard-drafts-title` ID and that its Aurora dashboard root matches the
selector. No ClojureScript markup change was needed.

The Playwright case now measures token-derived gaps and card positions,
thumbnail frame geometry and image integrity, keyboard focus, unfocused single
and multiple selection, Drafts grid/list styling, project-preview styling,
Libraries isolation, light appearance, and narrow-width containment. It
selects project headings at level 2 so nested file names cannot be mistaken
for project names. Selection checks account for CSS Modules-generated class
names.

## Visual evidence

Screenshots and the sanitized result file are in the owner-only directory
`~/.local/state/logos-penpot-native/p0-008b-browser/evidence/aurora-r1d1d2c-file-explorer-20261127/`.

![Aurora OFF baseline](/home/navidrezadoost/.local/state/logos-penpot-native/p0-008b-browser/evidence/aurora-r1d1d2c-file-explorer-20261127/file-cards-aurora-off.png)

![Aurora ON at 1600px](/home/navidrezadoost/.local/state/logos-penpot-native/p0-008b-browser/evidence/aurora-r1d1d2c-file-explorer-20261127/file-cards-1600x1000-aurora-on.png)

Additional captures: [hover](/home/navidrezadoost/.local/state/logos-penpot-native/p0-008b-browser/evidence/aurora-r1d1d2c-file-explorer-20261127/file-card-hover.png), [keyboard focus](/home/navidrezadoost/.local/state/logos-penpot-native/p0-008b-browser/evidence/aurora-r1d1d2c-file-explorer-20261127/file-layout-toggle-focus.png), [Drafts list](/home/navidrezadoost/.local/state/logos-penpot-native/p0-008b-browser/evidence/aurora-r1d1d2c-file-explorer-20261127/drafts-list-mode.png), and [390px geometry](/home/navidrezadoost/.local/state/logos-penpot-native/p0-008b-browser/evidence/aurora-r1d1d2c-file-explorer-20261127/file-cards-390x844-diagnostic.png).

## Measurements and isolation

| Viewport    | Computed grid gap | Card columns |
| ----------- | ----------------: | ------------ |
| 1600 × 1000 |              24px | 320px × 3    |
| 1280 × 800  |              24px | 320px × 2    |
| 960 × 720   |              16px | 320px × 1    |
| 720 × 900   |               8px | 320px × 1    |

At 390 × 844, the document and grid had no horizontal overflow. The content
area was 78px wide, and the card measured 46px wide at x=312. This follows the
existing fixed-sidebar layout. Full mobile usability remains outside this
phase; the test records the clipping and containment measurements instead of
claiming the card is usable at that width.

The thumbnail frame measured 1.500:1, with a 1px border and 6px radius. The
image and source were both 1.5:1, and the image stayed inside the frame. The
thumbnail response hash was unchanged across the Aurora reload.

With Aurora enabled, the file layout toggle used the Aurora palette; with the
flag disabled, it retained the previous palette. In light appearance, the
card, title, and layout-toggle computed styles were identical with and without
the Aurora root attribute. Project Files list rows measured 8px gap and 16px
block padding. Drafts measured 24px grid gaps and 8px list gap with 16px block
padding and 48px row minimum size. Project preview styles stayed equal before
and after switching its layout; its list rows retained 8px padding and
automatic row size. Project-page layout-toggle styles were equal with the
Aurora root attribute removed and restored.

The test account had no Library entries or Library header actions. On the
Libraries route, the File Explorer/Drafts selector did not match. The test
therefore verifies route-scope isolation, but could not compare a rendered
Library item or its action styles. A populated Library remains an evidence gap.

Single selection showed a selected border and inset shadow on the unfocused
card; the unselected, unfocused card had no shadow. Multi-selected cards had
the same border and inset shadow, and neither card had focus. No page errors
or console errors were recorded in the file-card or Workspace acceptance.

## Validation

- Prettier completed for both SCSS modules and the acceptance spec.
- Targeted Stylelint passed for `files.scss` and `grid.scss`.
- Non-clean `./scripts/ci --build frontend` passed with the native guide's
  Node 24.22.3 and Java 27 toolchain.
- `git diff --check` passed.
- Focused authenticated file-card Playwright case: **1 passed**.
- Original native Playwright suite: **6 passed**, including Dashboard,
  Workspace persistence/export, Drafts, overlay, hierarchy, and project-card
  drag-and-drop acceptance.
- The browser test resolved `--sp-xl` as 20px and `--sp-xxl` as 24px, and
  measured grid gaps of 24px at 1600px and 1280px, 16px at 960px, and 8px at
  720px. Its CSSOM check confirmed the compiled Drafts selector retains the
  global ID attribute and matches the rendered Drafts root.
- Workspace save returned HTTP 200 and displayed “Saved”; the text layer,
  frame, and rectangle remained after reload. PNG export produced `Board.png`
  (1,043 bytes).
- The project-card suite performed the existing drag-and-drop move and
  confirmed the file appeared in the destination project.

The native suite creates test projects and files and does not remove them. The
Drafts test created one file when that page was empty; later runs reused it.
These test records remain in the local test account.

## Final working-tree paths

- `frontend/src/app/main/ui/dashboard/files.scss`
- `frontend/src/app/main/ui/dashboard/grid.scss`
- `frontend/playwright/ui/specs/logos-native-file-cards-acceptance.spec.js`
- `docs/design/aurora-r1d1d2c-file-explorer.md`

No push was made.
