# LOGOS-V1-F4-C1-M1 — Aurora Dashboard Mobile Card Qualification

Status: AUTHOR DELIVERY ONLY. Isolated candidate, no integration, no push.

## 1. Scope

This report qualifies a minimal fix for the Aurora dashboard file-card
collapse at a 390px viewport. It reproduces the defect in a real browser,
traces the cause, applies an Aurora-only CSS correction, and adds a
width-sweep usability test.

The fix touches exactly two files:

- `frontend/src/app/main/ui/dashboard/grid.scss` (CSS fix)
- `frontend/playwright/ui/specs/dashboard-libraries-visual.spec.js` (test)

It does not touch the Sidebar (F4-C3), the Toolbar (F4-C2), the workspace, the
Polygon/Star geometry, or the Slate-Blue theme.

### Base

- Candidate parent: `14df9441b27b8214efaca8ab5288ac6845f4081f`
  (`logos/v1-f4-c1-aurora-dashboard`), the independently accepted F4-C1
  candidate.
- Worktree: `logos-wt/v1-f4-c1-m1-dashboard-mobile`, detached at the parent.

## 2. Defect reproduction

A Playwright probe opened the Drafts page in Aurora mode (`enable-logos-aurora-preview`)
and measured the first file card (`li.aurora-file-card`) at 1600, 1280, 960,
720 and 390px.

Before the fix, at 390px:

| Element | Width | scrollWidth | Note |
|---------|------:|------------:|------|
| card | 46px | 56px | inner content overflows the card |
| button | 28px | 48px | child overflows |
| info (`grid-item-info`) | 28px | 48px | overflows |
| meta (`grid-item-meta`) | 48px | 48px | wider than its 28px parent |
| title | 2px | 83px | effectively invisible |

Above 390px the cards render at 320px and are correct.

## 3. Root cause

Two factors combine:

1. **The dashboard shell is a fixed three-column grid.** `.dashboard`
   (`dashboard.scss`) is `grid-template-columns: 40px 256px 1fr` with a
   `40px` rail, a `256px` sidebar, and a `1fr` content column. At a 390px
   viewport the resolved columns are `40px 256px 94px`: the content column is
   only 94px, the `.dashboard-grid` inner box is 78px, and the card row track
   is 46px.

   This is **by design**. `docs/design/aurora-r1d-dashboard-redesign.md`
   (lines 82-84) states 390px is "diagnostic only; the current shell does not
   claim supported mobile navigation," and (lines 441-444) "Do not collapse
   the sidebar or invent new icons." The directive also forbids touching the
   F4-C3 Sidebar. The shell therefore stays as-is.

2. **The Aurora file card did not shrink its inner content to the card
   width.** `.aurora-file-card .grid-item-meta` had a fixed
   `padding-inline-end: $sz-40` (2.5rem = 40px) reserved for the floating
   action button, plus `padding-inline-start: var(--sp-s)` (8px). That is a
   48px minimum horizontal footprint. When the card shrank to 46px (content
   28px), the meta box stayed at 48px and overflowed, which in turn pushed the
   info box and title to an unusable width (2px).

The base (non-Aurora) layout has the same 94px content column but its
fixed-width 252px cards overflow the container instead of shrinking. Both are
non-responsive at 390px; this change addresses the Aurora presentation only.

## 4. The fix

`grid.scss`, all Aurora-gated:

- `.aurora-file-card` gets `container-type: inline-size`, making the card an
  inline-size container so rules key off the **card width**, not the viewport.
- A new `@container (max-width: 8rem)` block (128px, wider than the widest
  narrow-state card and narrower than every normal card):
  - `.grid-item-meta` padding becomes `var(--sp-s) var(--sp-xs)` (8px / 4px),
    dropping the 40px action reserve that could not fit.
  - `.grid-item-title` and `.grid-item-date` get `max-inline-size: none` so
    they fill the available width and truncate with ellipsis.
  - `.project-thumbnail-actions` moves to the corner (`inset-block-end: 0;
    inset-inline-end: 0`) so it does not force the meta box wider.

Every selector is prefixed with `body.default [data-logos-appearance="aurora"]`
(or a descendant of `.aurora-file-card`, which only exists in Aurora), so the
rule cannot apply to Default or Light themes.

### Compiled-CSS proof

`main.css` was recompiled for the two affected modules through the production
worker pipeline (`_worker.js compileSass` with `{ modules: true }`) and spliced
in place. The full diff against the C1 build is exactly:

- `container-type: inline-size;` added to `.main_ui_dashboard_grid__aurora-file-card`
  (and the pre-existing `placeholder_` duplicate, see 4.1).
- The `@container (max-width: 8rem)` block.

No other byte changed (verified by `diff`).

### 4.1 Pre-existing duplication

`placeholder.scss` imports `grid.scss` with `@use "./grid.scss" as g` for two
variables, so grid's CSS is emitted twice: once as
`main_ui_dashboard_grid__*` and once as `main_ui_dashboard_placeholder__*`.
This duplication already existed in the C1 baseline (12 matching rules in
each scope). My change adds one more duplicated block. The `placeholder_`
copy is dead CSS (no element carries `placeholder_aurora-file-card`), harmless,
and consistent with the existing pattern. Refactoring the `@use` is out of
scope for this minimal fix.

## 5. Before / after measurements

Playwright probe, first file card, Aurora ON:

| Width | Card | Thumb | Info | thumb overflow | info overflow | doc overflow | title ellipsis |
|------:|-----:|------:|-----:|:--------------:|:-------------:|:------------:|:--------------:|
| 1600 | 320 | 302 | 302 | no | no | no | ellipsis |
| 1280 | 320 | 302 | 302 | no | no | no | ellipsis |
| 960 | 320 | 302 | 302 | no | no | no | ellipsis |
| 720 | 320 | 302 | 302 | no | no | no | ellipsis |
| 390 | 46 | 28 | 28 | no | no | no | ellipsis |

At 390px after the fix the card scroll width equals its client width (44px),
the info box is 28/28 (was 48/28 overflowing), and the title gets 20px of
visible width (was 2px) with ellipsis intact.

Aurora OFF at 390px is unchanged: same `40px 256px 94px` shell, same 278px
base card. The change has no effect outside Aurora.

## 6. Automated test results

| Check | Result |
|-------|--------|
| `stylelint grid.scss placeholder.scss` | pass, 0 errors |
| `prettier -c grid.scss placeholder.scss` | pass |
| `prettier -c dashboard-libraries-visual.spec.js` | pass |
| Sass compile of the two modules (production worker) | pass, spliced into main.css |
| `dashboard-libraries-visual.spec.js` (5 tests) | 5 passed |
| `dashboard-libraries.spec.js` (context menu) | 1 passed |

The new test, "Aurora file cards stay usable across viewport widths", opens
Drafts, measures the file card at 390/720/960/1280/1600 and asserts, at every
width: ellipsis on the title, no card overflow, no thumbnail overflow, no info
overflow, no viewport overflow, and a title visible width > 8px. It then
confirms the file card button is keyboard focusable at 390px.

Note on `build:app:assets`: the full asset script fails after the Sass step at
its `rsync` call (`~/.local/bin/rsync` calls a missing `flatpak-spawn`). The
Sass compile itself completes and writes `main.css`; the failure is in image
copying, unrelated to this change. The browser runs used the C1 known-good
`public/` tree plus the recompiled `main.css`, so appearance matches C1.

## 7. Known limitations

- The dashboard shell is not responsive at 390px by design (fixed 296px
  navigation). This change makes the Aurora card content shrink cleanly within
  whatever width the shell provides; it does not claim full mobile navigation.
- The Aurora **library** card preview overflows its box at 390px
  (`library-thumbnail` scrollWidth 81 > clientWidth 26 in the existing spec
  output). That is the Library component, out of scope for this file-card
  fix, and the existing spec's 390px assertions do not check it. Noted for a
  future slice.
- The `placeholder_` duplicate of the new block is dead CSS, as in 4.1.

## 8. Protected checkout unchanged

The protected checkout at `74f4e307977f132f3b06fa011bd5abe4c92281b9` was only
read. Its HEAD and its dirty entries were not modified. The F4-C1 candidate
(`14df9441b2`), the F4-C3 Slate-Blue worktree, and the F4-C2 toolbar worktree
were not modified.
