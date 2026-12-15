# Logos R1-D1E0.1: Project Identity Alignment Fix

Date: November 28, 2026
Historical R1-D1E0 baseline: `12d6f33bd0`
R1-D1E0.1 parent commit: `62d720401de78cc154f6ef77470138d659447bab`

## Changed files

- `frontend/src/app/main/ui/dashboard/projects.cljs` — use the native folder icon for project identity; keep file previews in their file-preview area.
- `frontend/src/app/main/ui/dashboard/projects.scss` — align an 80×80 identity frame with project information and actions, keep responsive project columns, truncate titles, and style preview backgrounds.
- `frontend/playwright/ui/specs/logos-native-project-cards-acceptance.spec.js` — responsive, fallback, navigation, style, screenshot, and computed-geometry evidence.
- `docs/design/aurora-r1d1e0-project-identity-nav.md` — this implementation and verification record.

The four files listed above are the complete working-tree change for this alignment fix. The Recent/Deleted styling remains in the accepted baseline; this fix did not edit `deleted.scss`. No backend, API, database, editor, canvas, workspace logic, route, or state-management source changed. No global accent variable changed.

## Project identity and card behavior

The frontend project data has no project-logo field, and the icon catalog has no project-specific icon. The card uses the existing `folder` icon as the closest native project/folder symbol. The SVG source has a `0 0 16 16` viewBox and uses `currentColor` for its stroke. It renders at 32×32 inside an 80×80 frame without stretching. At the diagnostic 390px viewport, the available Dashboard content is only 68px wide, so the frame scales to 48×48 to remain inside the card.

Identity no longer uses file thumbnails. Actual thumbnails stay in the existing file-preview section in Grid; List mode keeps its current row presentation. Drafts keep their existing no-preview treatment. No API or data fields, synthetic images, descriptions, or contributor data were added.

Project cards use three columns when their content width is at least 864px, two columns from 576px through 863px, and one column below 576px. Project names keep their full title attribute and truncate with an ellipsis. Existing card actions and their handlers remain intact.

### Layout measurements

Before values come from the baseline native Chromium geometry captured before this change. Card widths are the first measured project card at each viewport; content widths are unchanged by the redesign.

| Viewport | Content width | Before columns / card width | After columns / card width |
|---:|---:|---:|---:|
| 1600px | 1278px | 2 / 627px | 3 / 410px |
| 1280px | 958px | 2 / 467px | 3 / 303px |
| 1186px | 864px | 2 / 420px | 3 / 272px |
| 1180px | 858px | 1 / 858px | 2 / 417px |
| 960px | 638px | 1 / 638px | 2 / 307px |
| 720px | 398px | 1 / 398px | 1 / 398px |
| 390px | 68px | 1 / 68px | 1 / 68px |

At a 390px viewport, the existing sidebar leaves only 68px for Dashboard content. The card remains in the one-column state, but this narrow content area limits its usable width; changing the sidebar is outside this phase.

At 864px content width, each of the three tracks measures 272px with two 24px gaps. The previous cover measured 625×125px at the 1600px viewport. The identity frame now measures 80×80px at regular widths and 48×48px at the 390px diagnostic viewport.

## Recent/Deleted navigation and color

The existing Recent and Deleted labels, click handlers, and routes remain unchanged. In Aurora, the control uses a bordered surface, compact rounded segments, a raised selected state, and muted inactive text. The test confirmed both selected states and route changes. Aurora-off and light-mode style samples returned the existing unsegmented appearance, and the `body.default` plus Aurora selectors keep the new appearance scoped.

Computed text contrast from the current Aurora palette:

- Selected text `#f7f8ff` on selected segment `#2e325c`: **11.48:1**.
- Inactive text `#c3cce9` on the navigation surface `#2a2f58`: **7.98:1**.
- Existing mint accent `rgb(126, 255, 245)` (`#7efff5`) would measure **11.56:1** on Aurora shell `#262a4b` and **10.14:1** on `#2e325c`.

The mint is the existing global default accent and is used by the deleted-info highlight through `--color-accent-primary`. The new Aurora highlight uses the scoped foreground token, while light mode keeps its current purple accent override. No global accent value changed.

## Verification and evidence

- Original native Chromium suite: **6 of 6 specs passed**. It covered Dashboard and Workspace save/reload/PNG export, file explorer and file-card behavior, overlay behavior, project controls, rename, and project drag/drop.
- Focused project-card spec: **passed** within the six-spec suite. It measures the identity frame, SVG and native-proportion symbol dimensions, icon/frame and identity/information center offsets, title truncation, action button boxes, card clipping, Grid thumbnails, List rows and all seven responsive viewports.
- Responsive results: **3 columns at 864px and wider**, **2 columns at 638–863px**, **1 column at 398px and 68px**.
- At 864px content width, measured tracks are 272px each with 24px gaps. Regular project identity frames measure 80×80px and their folder SVGs measure 32×32px; the SVG's `<use>` symbol measures 29×24px, preserving the catalog symbol's proportions. The frame and information centers align with a measured 0px offset. All three project action buttons measure 32×32px, with centered icons and no card clipping.
- Long project names use a single-line ellipsis. Grid file previews remain separate from the project identity. Aurora-off and light-theme isolation checks passed; List mode keeps its rows and names without file thumbnail images by design.
- Frontend production build: **passed** with the repository-compatible JDK 27 and system `rsync` on `PATH`.
- SCSS lint and format checks: **passed**. JavaScript formatting check: **passed**. The configured JavaScript lint script exits successfully without running a linter. Full `./scripts/ci --lint frontend` stops at the ClojureScript lint step because `clj-kondo` is unavailable in this environment.
- `git diff --check`: **passed**.
- No page errors or browser console errors were recorded.

Owner-only screenshots and computed measurements are saved under:

`/home/navidrezadoost/.local/state/logos-penpot-native/p0-008b-browser/evidence/aurora-r1d1e0-project-identity-nav-20261128/`

This directory contains the Aurora-off baseline, Aurora-on screenshots at all seven measured viewport sizes, `recent-nav.png`, `deleted-nav.png`, and `geometry.json` with measured track widths, preview and identity bounds, navigation computed styles, icon-fixture counts, and isolation samples. The six-spec run regenerated the evidence on November 28, 2026.

## Remaining limitations

The existing Recent and Deleted controls are `div` elements without keyboard tab stops. This visual-only change adds a visible `:focus-visible` style but keeps their existing markup and interactions, so keyboard users cannot reach those controls with Tab; address this in a separately authorized accessibility task. At a 390px viewport, the existing Sidebar leaves only 68px for Dashboard content. The identity frame shrinks to 48px, but this does not establish that the full card header, name, and actions are usable. Full mobile acceptance is deferred to R1-D1F.
