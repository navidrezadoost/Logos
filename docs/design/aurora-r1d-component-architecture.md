# Logos Aurora R1-D0 — Dashboard Component Architecture

- **Status:** D0 proposal; application code unchanged
- **Base:** `147801d85fae5e660e66800d2938a827357327e8`
- **Branch:** `logos/ui-aurora-r1d-dashboard-composition`

## Current component hierarchy

The live frontend is the existing Penpot ClojureScript application. Dashboard
screens use Rumext, Potok store events, reactive refs, and SCSS Modules. The
route is selected by the existing browser-history query token.

```text
dashboard-page*                                  (lazy route component)
└─ dashboard*                                    dashboard.cljs
   ├─ current-project context provider
   ├─ modal-container*                           modal portal setup
   └─ main.dashboard [key = current team ID]
      ├─ sidebar*                                 dashboard/sidebar.cljs
      │  ├─ organization-team-switch*
      │  ├─ sidebar-content*
      │  │  ├─ sidebar-search*
      │  │  ├─ Projects / Drafts links
      │  │  ├─ Fonts / Libraries links
      │  │  └─ pinned sidebar-project* rows
      │  └─ profile-section*
      │     ├─ subscription/plan content
      │     ├─ comments controls
      │     ├─ profile dropdown and submenus
      │     └─ logout
      └─ dashboard-content*                       dashboard.cljs
         ├─ progress-notification-widget*
         └─ route-selected page
            ├─ :dashboard-recent → projects-section*
            │  ├─ project header*                 projects.cljs
            │  ├─ optional team-hero*
            │  ├─ optional Recent/Deleted menu
            │  └─ project-item* per project
            │     ├─ project title/menu and inline rename
            │     ├─ pin / create / options actions
            │     ├─ import-form*
            │     └─ line-grid* → grid-item* file previews
            ├─ :dashboard-files → files-section*  files.cljs
            │  ├─ project-title* / header*
            │  └─ grid* → grid-item* file cards
            ├─ :dashboard-libraries → libraries-page*
            │  └─ grid* → grid-item-library* previews
            ├─ :dashboard-deleted → deleted-section*
            └─ other existing routes
```

The current conditional Templates panel is rendered as a sibling in
`dashboard-content*`. Its SCSS positions it absolutely at the viewport
bottom. D1-A may move the same component into normal scroll flow only with
Aurora enabled. Aurora OFF must retain the current positioning and appearance.
Prefer CSS-only positioning within the existing DOM; if markup must change,
keep one mounted instance and preserve its fetch, collapse preference, import
actions, analytics, focus, and keyboard behavior in `templates-section*`.

## Component and data ownership

| Component/namespace | Existing inputs and derived data | Existing actions and navigation | D1 presentation owner |
|---|---|---|---|
| `dashboard*` (`dashboard.cljs`) | Route props: `team-id`, `project-id`, section, profile, search; `refs/team`, `refs/projects`; current project, default project, team permission. | Initialize/finalize Dashboard for team; global Enter opens selected file; preserve team-keyed subtree remount; pass page props. | `dashboard.scss`, root composition in this namespace only if a wrapper must move Templates into flow. Do not move data/state logic. |
| `dashboard-content*` | Team, team projects, selected project, profile, default project, section, search, layout. Derives `can-edit`, deleted visibility, template feature gate. | Clears selected files on content click; chooses the existing route page; supplies progress notifications and template props. | `dashboard.scss`; keep route selection and permission checks intact. |
| `sidebar*` and `sidebar-content*` (`dashboard/sidebar.cljs`) | Team, profile, section, project, projects, default project, search term; pinned project list derived from non-deleted, non-default `:is-pinned` projects. | Projects/Drafts/Fonts/Libraries routes; pinned project open/rename/move; search; profile, comments, plan, logout actions. | `sidebar.scss`; no store state or navigation logic moves. |
| `organization-team-switch*` | `team`, `profile`, `refs/teams`, organization membership, subscription/license flags, current/selected organization, local menu state. | Open/close team picker; select team; open new tab for modifier-click; create team/organization; admin console; leave organization context menu. | `organization_team_switch.scss` and `organization_team_switch_menus.scss`; preserve inline/portal boundary and all permission predicates. |
| `projects-section*` (`dashboard/projects.cljs`) | Current team/projects/profile; recent-file map; permissions; default-team status; invitation eligibility; dismissed hero preference; project list sorted by `:modified-at`. | Fetch recent files and clear selection; create project; optional invite; navigate to deleted/recent. | `projects.scss`; a single DOM wrapper around repeated `project-item*` elements may support CSS grid. |
| `project-item*` | Project ID/name/count/modified-at/is-default/is-pinned/team-id; recent file summaries; `can-edit`; layout and visible limit. | Open project; rename; pin; create file; project menu/import; show all files. Nested `line-grid*` owns file drop targets. | `projects.scss`; keep the component state, callbacks, and menus. |
| `files-section*` (`dashboard/files.cljs`) | Current project/team, files filtered by project ID and sorted newest first, selected files, edit permission, shared layout preference. | Fetch files; clear selection; project breadcrumb; create file; pin; project menu/import. | `files.scss`; preserve anchor href, click interception and route params. |
| `grid*` / `line-grid*` (`dashboard/grid.cljs`) | Files, project, origin, limit, selected files, edit/restore permission, layout; dynamic width hooks. | Open, select, multi-select, drag/move, import files, menu, rename, restore; thumbnail generation on demand. | `grid.scss`; file-card composition is the only owner of card geometry. |
| `grid-item*` and children | File ID/name/thumbnail/revision/modified time/shared flag/deletion time/library summary; origin/layout/selected/permissions. | Keyboard/click open, selection, Shift+Arrow, drag/drop, rename, context/options menu; thumbnail load. | `grid.scss`; preserve thumbnail pixels, event target ownership, `grid` and `list` modes. |
| `libraries-page*` (`dashboard/libraries.cljs`) | Current team, shared files filtered by team, `library-summary` counts/samples, selected shared files; nil means loading. | Fetch shared files; clear selection; open/select/menu through shared grid. | `libraries.scss` and library-scoped `grid.scss` selectors. |
| `empty-grid-placeholder*`, `empty-project-placeholder*`, `loading-placeholder*` | `origin`, `can-edit`, `team-id`, `project-id`, file/project existence, drag state, dynamic card limit. | Create file, open import flow, external Libraries & Templates link, drag/drop. | `placeholder.scss`; same callbacks and analytics. D1 changes the three clickable action containers to semantic buttons. |
| `templates-section*` (`dashboard/templates.cljs`) | Existing built-in template list, current route, IDs, profile, team, collapse preference. | Toggle collapse, scroll templates, import selected template, external library link. | `templates.scss` and parent composition only; no fetching or import changes. |
| `deleted-section*` (`dashboard/deleted.cljs`) | Deleted projects/files, team/profile subscription, current section, layout. | Restore, delete permanently, clear trash, Recent/Deleted navigation. | Existing deleted styles stay outside the first D1 surface set unless the design review explicitly adds Trash. |

The `team.permissions` value is the authoritative frontend input for the
current controls. `can-edit` gates project/file creation and management.
Invitation eligibility uses `dnt/can-send-invitations?`. Deleted items and
restore/permanent-delete actions remain under existing permissions and
callbacks. R1-D must not recompute or copy those rules into presentational
components.

## State and event boundary

### Application logic — stays in current owners

- `dashboard*` reads refs, derives the active project, and starts/stops the
  team-scoped Dashboard data lifecycle.
- `dashboard-content*` chooses the page by the existing route section.
- Page components filter/sort existing refs and derive loading, empty, and
  permission states.
- `app.main.data.dashboard`, `app.main.data.project`, and `app.main.data.team`
  events remain the only place that performs Dashboard operations.
- `rt/nav` and `dcm/go-to-dashboard-*` remain the route owners.

### Interaction behavior — stays with its controls

- Local state for menus, inline rename, selection, drag previews, and
  collapsible Templates stays in the current components.
- `grid-item*` remains the owner of file keyboard, selection, drag/drop, and
  context-menu events.
- `project-item*` remains the owner of project actions and preview count.
- `sidebar-content*` and `organization-team-switch*` keep navigation and team
  selection behavior.
- D1 may improve native semantics for the existing empty-project actions.
  Current sidebar links render anchors without `href`, so their semantic role
  needs a Dashboard-only accessibility review before adding `aria-current`.
  Do not extend the shared `link*` behavior as a visual-only change.

### Presentation — D1 may change

- SCSS Module layout, card grouping, order/spacing, type scale selection,
  surfaces, border, radius, and responsive grid dimensions.
- Small presentational wrappers needed to create a CSS layout boundary.
- D1-A may move `templates-section*` from fixed overlay placement to a
  normal-flow secondary section after the current primary page content, only
  when Aurora is enabled.
- Empty action `div` to `button` conversion is excluded from the visual slices
  and requires a separate accessibility gate.

## Proposed component hierarchy

This is a DOM composition plan, not a new app component tree. D1 should retain
existing component owners and change only the minimum markup needed for the
project grid and Templates placement.

```text
dashboard-page* → dashboard*                     unchanged data owner
├─ current-project provider / modal container    unchanged
└─ main.dashboard [existing theme marker]
   ├─ sidebar*                                   existing owner
   │  ├─ team switcher
   │  ├─ search
   │  ├─ grouped navigation
   │  ├─ pinned projects
   │  └─ account/plan/comments
   └─ dashboard-content*                        existing route owner
      ├─ progress notifications                  unchanged
      └─ scrollable page surface
         ├─ route-specific page header           existing page owner
         ├─ optional team invitation banner      existing eligibility
         ├─ route-specific navigation            existing route section
         ├─ Projects: project-card grid
         │  └─ project-item* × N                 existing state/event owner
         │     ├─ project title and metadata
         │     ├─ project actions
         │     └─ recent file preview cards
         ├─ Project Files/Drafts: file grid/list
         │  └─ grid-item* × N                    existing file behavior owner
         ├─ Libraries: summary card grid
         │  └─ grid-item-library*                existing summary renderer
         └─ optional Templates section           existing component in flow
```

There is no proposed global Dashboard data adapter, view model, second store,
new API, or shared card design-system package.

## Component extraction decision

Do not extract a generic Dashboard card or header component in D1. The project
card, file card, and library summary have different data, events, permission
inputs, and accessibility patterns. The page headers also have distinct
contracts: project overview creates projects, Project Files includes a
team-scoped breadcrumb and file actions, Drafts has no breadcrumb, and
Libraries has no current primary action.

The only shared structure is a visual alignment pattern. Keep it in existing
CSS Modules until D1 shows repeated markup that can be extracted without
combining those contracts. The project-card grid wrapper is structural markup,
not a new stateful component.

## Styling ownership and portal boundaries

| Surface | Existing owner | D1 boundary |
|---|---|---|
| Shell/content | `dashboard.cljs` + `dashboard.scss` | Dashboard root and page layout only; do not edit `body`, global theme tokens, or Workspace rules. |
| Sidebar | `sidebar.cljs` + `sidebar.scss` | Sidebar-owned classes and existing `--logos-ui-*` values. |
| Team picker | `organization_team_switch.cljs` and its module styles | Existing inline dropdown; no state or team-menu behavior changes. |
| Projects | `projects.cljs` + `projects.scss` | Project wrapper and card presentation; no edits to data events. |
| Files and libraries | `files.cljs`, `libraries.cljs`, `grid.cljs` + corresponding SCSS Modules | Grid/list/card geometry and presentation. Preserve renderer-generated thumbnail images. |
| Empty/loading states | `placeholder.cljs` + `placeholder.scss` and existing DS placeholder | Keep one existing action per surface; don't add copy/actions. |
| Templates | `templates.cljs` + `templates.scss` | Parent placement can change; component behavior remains. |
| Project menus/dialogs | R1-C2 caller class and confirmation prop seams | Keep C2 opt-in markers. Do not edit shared menu or modal implementation. |
| Workspace and canvas | Workspace components/renderer | Out of scope; no style, shape, token, save, or export changes. |

Portal inventory, preserved from R1-C2:

- Project action and context menus can render outside `main.dashboard`; their
  Dashboard-only marker is carried through the existing caller `class` prop.
- Confirmation dialogs render in the body-level modal container; Dashboard
  generic confirms receive the optional R1-C2 presentation prop.
- The team picker, team-options menu, and organization context menu are
  rendered in the Dashboard subtree. They must not be assumed to inherit from
  a route child wrapper if D1 adds one.
- Workspace menus/dialogs receive no Dashboard marker. Their presentation
  must remain unchanged.

Do not add a marker to `body`, `.default`, `.light`, a shared portal root, or
the shared `@penpot/ui` package.

## Data fields permitted in the redesign

| View | Existing values available to the current UI | Display rule |
|---|---|---|
| Team | `team.id`, `team.name`, `team.is-default`, organization, permissions, subscription; `profile.fullname` and current photo resolution. | Show the current team and organization data already rendered. Do not add member count or plan status. |
| Project | `id`, `team-id`, `name`, `count`, `modified-at`, `is-default`, `is-pinned`, `deleted-at`. | Show name, existing count/time, and pin state. Do not infer a health/status label. |
| Recent project previews | Recent file summary values grouped by project ID. | Keep the existing recent ordering and visible limit. Do not fetch again for design. |
| File | `id`, `project-id`, `team-id`, `name`, `revn`, `modified-at`, `thumbnail-id`, `is-shared`, `will-be-deleted-at`, existing data background. | Show current thumbnail, file name, modified time, shared marker, and deletion time when existing view calls for it. |
| Library summary | Counts/samples for `components`, `colors`, and `typographies`; existing sample names and previews. | Preserve totals and sample subset. Do not describe the sample as a complete inventory. |
| Empty/loading | `files` nil/empty, project count, permission, drag state, origin, other-project/file existence. | Keep separate loading, editable, viewer, Drafts, and Libraries states. |

## D1 implementation dependency order

1. Capture the existing ON/OFF screenshots and route geometry at the D1-A
   base. Add no source changes until the expected layout differences are listed.
2. D1-A: place the existing Templates section in normal scroll flow only with
   Aurora ON. Keep Aurora OFF unchanged. Verify collapse, keyboard operation,
   import, and that it no longer covers page content.
3. D1-B: refine shell and page headers with Aurora-scoped SCSS. Preserve current
   localized headings, route, and focus behavior. Verify localized sidebar copy
   before proposing any group labels.
4. D1-C: add the project-grid wrapper and style existing project items as cards.
   Verify project actions, recent preview count, drag/drop, and long names.
5. D1-D: modernize file grid/list card presentation used by Project Files and
   Drafts. Verify multi-select, rename, shared badge, keyboard open, and menus.
6. D1-E: apply library-specific card and summary layout. Verify loading and
   viewer empty states remain distinct.
7. D1-F: complete sidebar polish and independently gated accessibility work.
   Button conversion requires callback/event, import-input, analytics,
   Enter/Space-once, focus, and nested-interaction checks.
8. Run each authorized slice's visual, accessibility, and behavior matrix.
   Keep Aurora opt-in, verify OFF compatibility, and capture the new baseline.

Each step is a reviewable slice. If one step changes a route, callback,
permission condition, stored preference, renderer output, or data shape, stop
that slice and return to architecture review.
