# Logos Aurora R1-D0 — Dashboard Redesign Specification

- **Status:** D0 design proposal; implementation not authorized
- **Base:** `147801d85fae5e660e66800d2938a827357327e8`
- **Branch:** `logos/ui-aurora-r1d-dashboard-composition`
- **Scope:** Native Penpot Dashboard presentation only

## Purpose

Later R1-D slices should make the Dashboard easier to scan and use. It should establish a
clear page heading, group projects into distinct cards, make file previews and
actions easier to find, and keep the content area useful when it contains only
one or two items. This is a composition change built on the existing Aurora
colors and Penpot Design System.

The full proposal covers presentation; the empty-state semantic change remains separately gated. It
does not change data, backend calls, permissions, route meaning, project/file
actions, saved documents, canvas rendering, or export output. The full
functional boundary is in the [component architecture](aurora-r1d-component-architecture.md)
and the [regression plan](aurora-r1d-regression-plan.md).

## Evidence and current experience

The reviewed source is the native Rumext Dashboard at
`frontend/src/app/main/ui/dashboard.cljs`, with page components under
`frontend/src/app/main/ui/dashboard/`. The current approved Aurora preview
uses `data-logos-appearance="aurora"` at the Dashboard root. R1-C2 adds
separate caller-owned markers for portal menus and confirmations.

Current visual references are available outside Git under
`$HOME/.local/state/logos-penpot-native/p0-008b-browser/evidence/aurora-r1c1/`:
`projects-after-on.png`, `project-files-after-on.png`, `drafts-after-on.png`,
and `libraries-after-on.png`. The original captured layout is also represented
by `docs/reports/baseline-001/evidence/dashboard.png`.

Observed issues that this redesign addresses:

- Project entries span the content width, while their recent file previews
  stay packed at the left. This leaves large unused areas for short rows.
- A single file card sits at the top left of a very large blank page.
- Project and file names, supporting information, and actions have little
  visual separation.
- Project actions depend on hover or focus, which makes their availability
  less clear on touch devices.
- The optional Libraries & Templates panel is absolutely positioned at the
  bottom of the content viewport. When expanded, it covers part of the page.
- The sidebar has all required destinations, but its team picker, search,
  navigation, pinned projects, subscription content, and account controls have
  similar visual weight.

## Design principles

1. Keep the existing information architecture and labels. Use `Projects`,
   `Drafts`, `Libraries`, and the current project name as rendered today.
2. Group existing content by its existing owner: one team overview, one card
   per project, and one card per file or shared library file.
3. Make the current page, primary action, and current team easy to find before
   decorative detail.
4. Use the existing Penpot Design System for controls, typography, spacing,
   and focus behavior. Use Aurora custom properties only inside the Dashboard
   root and the R1-C2 opt-in portal seams.
5. Keep all available actions visible at rest on touch layouts. On pointer
   layouts, hover may add emphasis, but it must not be the only way to discover
   or reach an action.
6. Do not add labels, counters, status, metadata, or shortcuts that the
   current frontend does not already have.
7. Preserve the image pixels and aspect of rendered file thumbnails. Do not
   put gradients, tints, badges, or overlays over the document preview itself.

## Before and after wireframes

### D0 review corrections

The architecture review approved this proposal with these constraints:

- Scope every D1 geometry and layout change to the Dashboard Aurora marker.
  Aurora OFF must retain the existing DOM behavior and appearance. Prefer CSS
  composition; if markup must change, preserve the OFF path and mount each
  existing component only once.
- Base responsive columns on actual content-container width after the existing
  296px sidebar and page insets. Two project columns need 864px of usable
  content (420px per card plus a 24px gap). Single-column cards must shrink to
  the available width. A 390px viewport is diagnostic only; the current shell
  does not claim supported mobile navigation.
- Keep existing contextual headings and localization. The Projects overview
  retains its current team-name heading. Do not add a `WORKSPACE` label or any
  other visible label unless its localized copy already exists.
- Treat conversion of empty-state action containers to native buttons as a
  separate accessibility change. Exclude it from cosmetic layout slices until
  callback/event equivalence, import-input behavior, analytics metadata,
  keyboard activation, and nested-interactive behavior have been verified.

D1 has six independently reviewable and reversible slices. D1-A addresses only
Templates placement. Do not combine later slices into one commit, and stop
after each authorized slice.

The wireframes show composition only. They do not add product labels or
actions. `•••` denotes an existing options control; `+` denotes an existing
create action.

### Projects overview

**Before — current DOM and styles**

```text
┌─ sidebar: 40px rail + 256px navigation ─┐┌─ content: header row ───────────┐
│ team switcher                           ││ [existing team-name heading] [view] [New] │
│ Search                                  │├─ Recent ───────────── Deleted ──┤
│ Projects / Drafts                       ││ Project name  count, modified  •••│
│ Sources / Pinned projects               ││ [file preview]                    │
│ subscription / profile                  ││                                   │
└─────────────────────────────────────────┘│ Project name  count, modified  •••│
                                            │ [file preview]                    │
                                            │                                   │
                                            │ Libraries & Templates drawer      │
                                            │ (absolute panel overlays content) │
                                            └───────────────────────────────────┘
```

**After — proposed composition (existing contextual heading retained)**

```text
┌─ sidebar ────────────────────────────────┐┌─ page heading ────────────────────┐
│ team switcher                            ││ [existing team-name heading] [view] [New project]
│ Search                                   │├───────────────────────────────────┤
│ existing localized group labels          ││ [existing team invitation banner] │
│   existing Projects link                │├─ Recent ───────────── Deleted ────┤
│   existing Drafts link                   ││                                   │
│ SOURCES                                  ││ ┌─ Project card ─────┐ ┌─ Project card ─────┐
│   existing Fonts link                    ││ │ name        [pin]  │ │ name        [pin]  │
│   existing Libraries link                ││ │ count • modified •••│ │ count • modified •••│
│ existing pinned-project heading         ││ │ [file] [file] [+]   │ │ [file] [file] [+]   │
│   existing pinned names                ││ │ [Show all files]    │ │ [Show all files]    │
│                                         ││ └────────────────────┘ └────────────────────┘
│ subscription / profile                  ││ ... more project cards ...         │
└─────────────────────────────────────────┘│ Libraries & Templates below feed  │
                                            └───────────────────────────────────┘
```

Project columns use the available content-container width, not viewport width
alone. Use two columns only when at least 864px remains after the sidebar and
page insets (420px per card plus the 24px gap); otherwise use one column and
allow the card to shrink to the available width. The team invitation
banner remains conditional and dismissible. The Recent/Deleted control remains
available only where it is today. The Templates panel moves into the scroll
flow below the primary page content; its current collapse preference and
import actions remain intact.

### Project Files

**Before**

```text
┌─ sidebar ──────────────────────┐┌─ Projects / Long project title ─ [grid/list] [+ New file] [pin] [•••]
│ same navigation                │├──────────────────────────────────────────────────────────────────
│                                ││ [file card]                                                       │
│                                ││                                                                     │
│                                ││                                                                     │
└────────────────────────────────┘└─────────────────────────────────────────────────────────────────────┘
```

**After**

```text
┌─ sidebar ──────────────────────┐┌─ Projects / Long project title ─────────────── [grid/list] [+ New file] [pin] [•••]
│ same navigation                │├──────────────────────────────────────────────────────────────────────────────────
│                                ││ ┌─ file card ───────┐ ┌─ file card ───────┐ ┌─ file card ───────┐
│                                ││ │                   │ │                   │ │                   │
│                                ││ │  existing preview │ │  existing preview │ │  existing preview │
│                                ││ │                   │ │                   │ │                   │
│                                ││ │ filename    [•••] │ │ filename    [•••] │ │ filename    [•••] │
│                                ││ │ modified time     │ │ modified time     │ │ modified time     │
└────────────────────────────────┘└──────────────────────────────────────────────────────────────────────────────────┘
```

The project breadcrumb remains the first item in the heading. Its link keeps
the active Team ID and current browser-history behavior. Long names truncate
with the full name available through the existing title/accessible name. Grid
and list views remain available and retain their persisted preference.

### Drafts

```text
┌─ sidebar: Drafts is current ───┐┌─ Drafts ─────────────────────────────── [grid/list] [+ New file]
│ same navigation                │├─────────────────────────────────────────
│                                ││ ┌─ file card ───────┐ ┌─ file card ───────┐
│                                ││ │ preview           │ │ preview           │
│                                ││ │ filename          │ │ filename          │
└────────────────────────────────┘└─────────────────────────────────────────┘
```

Drafts keeps its own heading. It does not gain a Projects breadcrumb, project
pin, rename-project action, or project options menu. Existing file creation,
selection, rename, file menu, and open actions remain governed by the same
permissions and handlers as today.

### Libraries

```text
┌─ sidebar: Libraries is current ┐┌─ Libraries ────────────────────────────
│ same navigation                │├────────────────────────────────────────
│                                ││ ┌─ shared file card ─┐ ┌─ shared file card ─┐
│                                ││ │ components  count  │ │ components  count  │
│                                ││ │ colors      count  │ │ colors      count  │
│                                ││ │ typography  count  │ │ typography  count  │
└────────────────────────────────┘└────────────────────────────────────────┘
```

Library cards retain the existing component, color, and typography counts and
sample previews from `:library-summary`. They use a consistent card frame and
content rhythm. Samples remain summaries; the layout must not imply that a
partial sample is the full library. The existing viewer message and empty
library guidance remain unchanged.

## Surface specifications

### Team and Projects overview

- **Hierarchy:** Team picker and workspace navigation stay in the sidebar.
  The page header retains the existing localized team-name heading, layout
  toggle, and New project action. The existing optional team invitation banner sits below the heading.
  Recent/Deleted navigation precedes a responsive project-card grid.
- **Data:** `team` name, `team.permissions`, `profile`, projects filtered to the
  current `team-id`, and recent files grouped by `project-id`. Use existing
  project `:name`, `:count`, `:modified-at`, `:is-pinned`, and `:is-default`.
  Do not synthesize a project status or new count.
- **Actions:** Preserve New project, project open, pin/unpin, New file, project
  options, rename, import, show all files, Recent/Deleted navigation, team
  invitation, and drag files onto project destinations. Do not show project
  management actions for Drafts or when `can-edit` is false.
- **Owner:** `projects-section*` composes `header*`, `team-hero*`, deleted
  navigation, and existing `project-item*` in `projects.cljs`. D1 may add one
  presentation-only wrapper around the repeated project items so CSS can lay
  them out as a grid. The project items keep ownership of their state and
  events.
- **Responsive:** Use actual content-container width. Use two columns only at
  864px or wider (420px per card plus a 24px gap); below that, use one column
  and let cards shrink to the available width. Viewport width alone is not the
  breakpoint.
  The hero and Recent/Deleted navigation span the grid. Do not shrink embedded
  file previews below their readable minimum; let `line-grid*` calculate the
  visible count from its existing width hook.
- **Keyboard/focus:** Keep all project actions keyboard reachable. Keep focus
  visible on the project title, pin, create, menu, and show-all controls. The
  action group is visible at rest; focus and hover may add a raised surface.
  Do not change `Enter`, `Shift+Arrow`, context-menu, or drag/drop handlers.
- **Visuals:** Card title uses DS `title-medium` (20px); supporting count/time
  uses `body-small` (12px). Project cards use a raised Aurora surface with a
  1px border and 12px radius. Use 24px between cards and 16px inside. Recent
  file previews remain on their existing 3:2 thumbnail canvas.
- **Accessibility:** Retain the project heading semantics and add an explicit
  accessible name to icon-only controls only if the shared button does not
  already supply one. Keep selected, pressed, and disabled states exposed via
  existing attributes. Do not rely on color alone to indicate the active
  Recent/Deleted section.
- **Risk/rollback:** Medium/high: responsive nesting affects dynamic file
  preview count and card action placement. File drops are handled by nested
  `line-grid*` targets. Revert the project item wrapper and its scoped styles
  to return to the current full-width rows.

### Project Files

- **Hierarchy:** Heading/breadcrumb and controls form one aligned header row.
  The file grid starts at a consistent page inset and uses a responsive grid
  with clear card boundaries. The optional Templates panel follows the page
  content in normal scroll flow.
- **Data:** `project`, `team`, `refs/files` filtered by `:project-id`,
  `refs/selected-files`, and each file's existing `:name`, `:thumbnail-id`,
  `:revn`, `:modified-at`, and `:is-shared` fields. Use the rendered image
  from the current thumbnail ID and preserve lazy loading.
- **Actions:** Preserve breadcrumb to current Team's Projects, New file,
  pin/unpin, project menu, grid/list toggle, file open, selection, rename,
  options menu, import, drag/reorder/move, and supported multi-select actions.
- **Owner:** `files-section*`, its `header*`/`project-title*`, `grid*`, and
  `grid-item*`; styles stay in `files.scss` and `grid.scss`. Keep route
  resolution and click interception in `files.cljs`.
- **Responsive:** Use `auto-fit` columns with a 220px card minimum and a
  maximum card width near 320px. At 720px content width or lower, use one
  column. Keep the project breadcrumb and primary action visible; wrap actions
  to a second row without hiding or relocating controls.
- **Keyboard/focus:** Preserve Enter-to-open, focusable grid/list radio group,
  file selection, Shift+Arrow multi-selection, context menu, and focus return.
  Use a visible 2px focus indicator outside the card edge. Do not make the
  whole card a new nested link because it already contains independent
  controls.
- **Visuals:** File title uses `body-medium` (14px), modified time and shared
  label use `body-small` (12px). Preview uses the current canvas pixels without
  recoloring or cropping. Card radius 12px, internal spacing 12–16px, grid gap
  24px. Keep list rows compact and align title, shared badge, modified time,
  and options control.
- **Accessibility:** The file card keeps its current button role/name and
  keyboard behavior. Shared-library badge retains its accessible label. Long
  names ellipsize visually but expose the full name to assistive technology.
  Selection must not be represented only by color.
- **Risk/rollback:** High: selection, drag, context menu, and thumbnail sizing
  share `grid-item*`. Roll back only its Aurora-scoped geometry and card rules;
  do not revert shared UI or renderer changes because none are planned.

### Drafts

- **Hierarchy/data/actions:** Reuse `files-section*` and `grid*` with the
  existing default-project ID. Keep the Drafts title and files from the
  default project. Preserve creation, import, file options, selection,
  renaming, and open behavior.
- **Owner:** `project-title*` selects the Drafts heading in `files.cljs`;
  `sidebar-content*` marks Drafts current in `sidebar.cljs`.
- **Responsive:** Same file-grid breakpoints and list mode as Project Files.
- **Keyboard/focus:** Same file-card behavior. Keep focus on the Drafts heading
  after keyboard navigation using the current focus scheduling helper.
- **Visuals:** Same page-heading scale and file-card system. Use a subtle
  current-nav marker and text weight in addition to color.
- **Accessibility:** No project breadcrumb or project-only action may be
  presented as belonging to Drafts. Keep its H1 and its active sidebar state.
- **Risk/rollback:** High because Drafts shares the file route. Revert the
  styling through the common file-card module and keep the Drafts route branch
  untouched.

### Libraries

- **Hierarchy:** Page heading, then shared file cards in the same responsive
  grid/list system. The asset summary sits inside the preview region, separated
  from the file name and modified time.
- **Data:** `refs/shared-files` filtered by current `:team-id`; file `:name`,
  `:modified-at`, and `:library-summary` counts/samples for components, colors,
  and typography. Keep `nil` distinct from an empty collection while loading.
- **Actions:** Preserve open, selection, context/options menu, existing
  permission checks, and the Libraries & Templates external link in the
  current empty state. Do not add a library-create action.
- **Owner:** `libraries-page*` in `libraries.cljs`; shared card renderer
  `grid-item*` and summary `grid-item-library*` in `grid.cljs`; styles in
  `libraries.scss` and `grid.scss`.
- **Responsive:** Keep the current grid-only layout; Libraries has no layout
  toggle today. Use the same responsive card columns as files. Inside each
  summary, stack asset sections at narrow card widths; cap preview height by
  content rather than a fixed 612px card height.
- **Keyboard/focus:** Keep selection and menu activation patterns; focus ring
  must surround the card without clipping the preview. Do not intercept asset
  sample clicks because they are not currently actions.
- **Visuals:** Keep sample count and sample order. Use muted section labels and
  high-contrast asset names; use existing component preview SVG, color bullet,
  and typography sample components without changing their artwork.
- **Accessibility:** Preserve loading/empty distinction and the viewer-role
  subtitle. Do not announce sample count twice if the existing summary already
  includes it.
- **Risk/rollback:** Medium/high: the same grid card code handles file and
  library origins. Scope library rules to the existing `library-item` class
  and `:origin :libraries` presentation; do not alter shared data extraction.

### Project card

- **Hierarchy:** Project name is the first line. Existing count and relative
  modified time form the secondary line. Pin, New file, and options controls
  align to the trailing edge. Recent files appear below in a compact preview
  row. Show all files appears only when existing `limit` logic says more files
  are available.
- **Data/actions:** Existing project fields only: ID, name, count,
  modified-at, is-default, is-pinned, team-id, and the recent file summaries.
  Keep title open, rename, pin, create, import, project menu, and file drop
  targets.
- **Owner:** Existing `project-item*`; no separate project-card component in
  the first D1 pass. Extract one only if the same presentation is reused by
  another route and a source review shows a maintenance gain.
- **Responsive:** Card is full width within its project-grid cell. At one
  column, use the available width. At two columns, show only the number of
  existing recent previews that fit. Do not create a second preview fetch.
- **Keyboard/focus:** Make title, pin, create, menu, and show-all targets
  visible to keyboard users; preserve the separate title/context-menu target.
  Keep menu-open actions visible while a portal menu is open.
- **Visuals/accessibility:** Surface radius 12px, header/content separation by
  border and spacing, title `title-medium`, metadata `body-small`. Preserve
  accessible labels and `aria-pressed` on pin/menu controls.
- **Risk/rollback:** Same as Projects overview. The existing `project-item*`
  can return to its full-width row without changing its event handlers.

### File card

- **Hierarchy:** Preview first, then filename and modified time; shared badge
  overlays a reserved corner of the card frame, never the document pixels;
  options remain trailing or appear in a consistent card corner. List mode
  presents the same fields in one row.
- **Data/actions:** Existing file fields and `origin`, `can-edit`,
  `can-restore`, `selected-files`, and `layout` props. Preserve open, rename,
  select, multi-select, drag, options, restore, and library behavior as
  currently enabled.
- **Owner:** `grid-item*`, `grid-item-thumbnail*`, `grid-item-library*`, and
  `grid-item-metadata*` in `grid.cljs`.
- **Responsive/keyboard:** Same responsive grid as Project Files. Keep existing
  Enter, Shift+Arrow, drag/drop, context-menu, and selection patterns. Always
  display the options target on coarse-pointer devices; focus-within must also
  reveal it on keyboard.
- **Visuals/accessibility:** Preserve 3:2 thumbnail aspect, lazy image load,
  image decoding, and thumbnail rendering. Give the name a clear 14–16px role;
  metadata is 12px. Keep visible selected, shared, and restore states with
  non-color cues. Use at least 44px hit targets for newly composed controls;
  keep existing larger targets unchanged.
- **Risk/rollback:** High because file action and drag behavior shares the card
  root. Make presentation changes in SCSS first; avoid changing event-bearing
  elements unless required for the documented empty-state accessibility fix.

### Dashboard header

- **Hierarchy:** One page title/breadcrumb on the leading side; view toggle
  and primary action on the trailing side. Secondary pin/options actions follow
  primary actions. Allow a second row at narrow widths rather than shrinking
  the title to unreadable text.
- **Data/actions:** Existing team/project/profile props and `can-edit` gates.
  Projects header retains the layout toggle and New project. Project Files
  retains breadcrumb, layout toggle, New file, pin, and options. Drafts retains
  its title and supported file actions. Libraries keeps its current title.
- **Owner:** Keep page-specific `header*` and `project-title*` functions in
  `projects.cljs`, `files.cljs`, `libraries.cljs`, and `deleted.cljs`. Do not
  add a generic header component in D1: the existing headers do not share the
  same data or action contract.
- **Responsive:** At 720px and below, use title truncation and a wrapped action
  row. Never hide the primary action or make the breadcrumb unreachable.
- **Keyboard/focus/accessibility:** Retain H1/H2 levels and button semantics.
  The Projects breadcrumb remains a real anchor with its existing team-scoped
  `href`; preserve click interception, Enter, and browser history.
- **Visuals:** Page title uses `title-large` (24px) on desktop and `title-medium`
  (20px) in compact layouts. Use 24px vertical space around the header; align
  controls to the title baseline.
- **Risk/rollback:** Medium. Each page header can be rolled back within its own
  stylesheet without changing its navigation callbacks.

### Sidebar

- **Hierarchy:** Retain current team switcher at the top; Search; grouped
  workspace destinations (Projects, Drafts); Sources (Fonts, Libraries);
  pinned project names; and fixed account/subscription area at the bottom.
  Establish stronger separation between these groups and a clear active row.
- **Data/actions:** Existing `team`, `profile`, `projects`, `project`, route
  `section`, and `search-term`; pinned projects are non-deleted,
  non-default projects sorted by name. Preserve team/organization switching,
  search, route changes, pinned project open/rename/move, comments,
  subscription CTAs, profile menu, and logout.
- **Owner:** `sidebar*` owns the nav shell; `sidebar-content*` owns search and
  destination groups; `organization-team-switch*` owns switcher state and
  menus; `profile-section*` owns account and subscription controls. Styles stay
  in `sidebar.scss` and switcher modules.
- **Responsive:** Keep the current 296px total navigation shell (40px rail plus
  256px sidebar) in D1. At tablet widths, the page content becomes one column.
  Do not collapse the sidebar or invent new icons: there is no current
  collapsed-nav state, and the destinations currently render as text. Full
  phone-width navigation needs a separate interaction decision.
- **Keyboard/focus:** Preserve current Enter navigation, focus scheduling,
  team-menu keyboard behavior, search behavior, and profile submenu behavior.
  Active nav is communicated by shape/weight/marker and text, not color alone.
  The current `link*` renders an anchor without `href`; inspect its
  accessibility role before adding `aria-current`. Do not alter the shared
  link component or route handlers in a visual-only change.
- **Visuals:** Sidebar stays visually distinct from the content surface. Use
  `headline-small` (12px uppercase) for group labels and `body-medium` (14px)
  for destinations. Use 8px row gaps, 16px section gaps, and a 2px focus ring.
  Current-team name remains primary; organization name and subscription badge
  remain secondary.
- **Accessibility:** Keep every destination and profile action reachable by
  keyboard. Preserve team name alt text and selected/open ARIA attributes.
  Team options remain conditional on existing permission and organization
  ownership rules.
- **Risk/rollback:** High because sidebar owns navigation and several menus.
  Keep markup and handlers; roll back only scoped styles and any
  presentation-only wrappers.

### Empty and loading states

- **Hierarchy/data:** Keep the existing distinct states: loading placeholder;
  editable empty project actions; compact add-file tile when other content
  exists; viewer empty message; Drafts empty message; and Libraries empty state.
  Do not show a blank Dashboard if the default Drafts project is the only
  project.
- **Actions:** Preserve Create file, Import, Explore Libraries & Templates,
  and existing drag/drop targets. Preserve all permission gates and the
  existing “other files or projects” condition.
- **Owner:** `empty-grid-placeholder*`, `empty-project-placeholder*`, and
  `loading-placeholder*` in `placeholder.cljs`; library/viewer copy comes from
  existing DS empty-placeholder calls. Styles remain in `placeholder.scss` and
  the DS empty-state module.
- **Responsive:** Stack three empty-project options vertically below 720px;
  use one row above that width. Keep copy readable and avoid horizontal scroll.
- **Keyboard/focus/accessibility:** The three editable empty-project options
  are clickable `div` elements today. Defer native-button conversion to a
  separate approved accessibility slice. Before that change, verify
  `type="button"`, import-input behavior, event propagation, analytics
  metadata, Enter/Space activation exactly once, focus, and no nested
  interactive elements. Keep the compact add tile a native button and ensure
  its accessible name is “Create file”.
- **Visuals:** Use one heading, one short existing description, then distinct
  action cards. Primary file creation may use the existing primary button
  variant; import and external library browsing keep their supported actions.
  Do not add guidance text absent from the localization catalog.
- **Risk/rollback:** Medium. Keep the semantic-button proposal outside this
  visual slice. Roll back only the Aurora-scoped card layout if it fails.

## Palette, type, and geometry

Use the existing Aurora values from `dashboard.scss` and existing R1
contracts:

| Role | Value | Use |
|---|---|---|
| Shell | `#262A4B` | Dashboard outer surface |
| Sidebar | `#222640` | Navigation surface |
| Surface | `#2A2F58` | Project/file card base where needed |
| Raised | `#2E325C` | Selected, hover, or focused state |
| Border | `#40466F` | Card and group boundaries |
| Primary text | `#F7F8FF` | Headings and important names |
| Muted text | `#C3CCE9` | Metadata and supporting labels |
| Subtle text | `#969FBE` | Disabled/inactive supporting detail only |
| Aurora blue | `#315FD8` | Reserved in R1; keep unused until an approved control use and contrast review |
| Destructive | Existing DS destructive value | Destructive actions retain semantic styling |

Do not override global theme tokens or use the document canvas color for UI
surfaces. Keep the existing Design System primary button colors unless D1
approves an Aurora-specific primary action. Gradients, if used in D1, are
limited to a low-contrast shell background transition; cards and text remain
on solid surfaces. The Dashboard must still work with the existing `.light`
theme, which keeps its current DS colors.

Use DS typography mixins: `title-large` (24px) for main titles,
`title-medium` (20px) for project names, `body-medium` (14px) for file names
and nav labels, `body-small` (12px) for counts/times, and `headline-small`
(12px uppercase) for group labels. Body copy must not fall below 12px. Use
existing `--sp-*` tokens: 8px control gaps, 12–16px card padding, 24px page
grid gaps, and 32px section separation. Use 8–12px radii for cards and 1px
decorative borders. Keep hit areas at least 44px for any new or resized
interactive control.

Every foreground/surface pair must reach WCAG 2.2 AA contrast: 4.5:1 for
normal text, 3:1 for large text and meaningful non-text boundaries. Confirm
the actual computed styles after implementation; the palette table is a design
starting point, not contrast evidence.

## Responsive contract

The first implementation is desktop/tablet focused and retains the existing
sidebar width and route structure:

| Viewport | Proposed behavior |
|---|---|
| 1440px and wider | Use two project cards only when actual content width is at least 864px; file cards use available columns up to a comfortable maximum; page header remains one row. |
| 960–1439px | Derive columns from actual content width; never use two project columns below 864px of content. File cards reflow to fewer columns; page padding reduces from 32px to 24px. |
| 720–959px | One project column unless actual content width reaches 864px; file columns follow their own minimum card width; header actions can wrap; existing sidebar remains 296px wide. |
| Below 720px | Diagnostic only: keep controls and content reachable where possible, but do not claim supported mobile navigation. Do not hide the existing sidebar or invent a collapse control; return with a separate mobile-navigation proposal. |

Validate 1600×1000, 1280×800, 960×720, 720×900, and 390×844. At 390px, record the current shell limitation as a diagnostic; do not treat it
as a supported acceptance width or claim mobile navigation is solved.

## Approval gate

This document defines the approved direction for later D1 slices. The review
authorizes D1-A only. D1-A must preserve Aurora OFF behavior and move the
existing Templates panel into normal scroll flow only when Aurora is enabled.
Project/file recomposition and empty-state button conversion remain separate
slices and require their own acceptance.
