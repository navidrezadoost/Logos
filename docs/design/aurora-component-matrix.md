# Aurora R0 — Component and Style Ownership Matrix

Every stylesheet below is a component SCSS Module unless marked global. The
components use `stl/css` in the associated ClojureScript namespace. Theme
values come from `.default` or `.light` and the shared Design System token
mapping unless noted.

| Component | UI source | Style source | DOM boundary and shared dependencies | Risk |
|---|---|---|---|---|
| Dashboard root | `frontend/src/app/main/ui/dashboard.cljs` | `frontend/src/app/main/ui/dashboard.scss` | `<main>` `.dashboard` root owns a three-column/two-row CSS Grid; mounts sidebar and dashboard content. | High: fixed shell geometry, global theme variables. |
| Dashboard header and project navigation | `frontend/src/app/main/ui/dashboard/files.cljs` | `frontend/src/app/main/ui/dashboard/files.scss` | Header has `data-testid="dashboard-header"`; project title/breadcrumb and actions use module classes; consumes DS colors, borders, sizes, and shared Dashboard helpers. | Medium: navigation layout, long-title truncation, action states. |
| Sidebar | `frontend/src/app/main/ui/dashboard/sidebar.cljs` | `frontend/src/app/main/ui/dashboard/sidebar.scss` | `<nav>` `.dashboard-sidebar`; contains switcher, search, Projects, Drafts, sections, subscription and profile. Uses theme panel variables and imports `common-dashboard.scss`. | High: fixed width/scrolling, common helpers, many interactions. |
| Team switcher | `frontend/src/app/main/ui/dashboard/organization_team_switch.cljs` | `frontend/src/app/main/ui/dashboard/organization_team_switch.scss` and `organization_team_switch_menus.scss` | Button plus team/organization dropdown structure; menu may portal. Depends on DS colors, spacing, typography, z-index, and theme conditionals. | High: portal inheritance, keyboard navigation, team changes. |
| Projects overview | `frontend/src/app/main/ui/dashboard/projects.cljs` | `frontend/src/app/main/ui/dashboard/projects.scss` | Project cards/rows within Dashboard content; imports shared Dashboard styles and DS tokens. Actions appear on hover or focus. | Medium: responsive list/grid and hover/focus action visibility. |
| File cards and thumbnails | `frontend/src/app/main/ui/dashboard/grid.cljs` | `frontend/src/app/main/ui/dashboard/grid.scss` | Grid/list rows, file cards, thumbnails and empty/create affordance. Thumbnail image pixels are document output. | High: must not tint or alter thumbnail pixels; layout and scrolling are data-dependent. |
| Empty and import states | `frontend/src/app/main/ui/dashboard/files.cljs`, `dashboard/import.cljs` | `frontend/src/app/main/ui/dashboard/files.scss`, `dashboard/import.scss`, `dashboard/placeholder.scss` | Empty placeholder, create/import controls and loading content; shared DS controls and tokens. | Medium: empty/loading/error and permission states differ. |
| Menus and dropdowns | Dashboard menu call sites including `dashboard/sidebar.cljs`, `dashboard/project_menu.cljs`, and shared `frontend/src/app/main/ui/components/dropdown_menu.cljs` | Component styles plus shared menu styles under `frontend/src/app/main/ui/components/` and `frontend/src/app/main/ui/ds/layout/` | Menu content may render in a portal rather than under `.dashboard`; relies on shared z-index and theme variables. | High: global reach, portal scope, focus and keyboard behavior. |
| Buttons and form controls | `frontend/src/app/main/ui/ds/buttons/`, Dashboard forms | `frontend/src/app/main/ui/ds/buttons/*.scss`, `frontend/src/app/main/ui/forms.scss`, component-local sheets | Shared DS buttons, icon buttons, input styles and Dashboard-specific control states. | High: shared across screens; preserve dimensions, focus, disabled and error states. |
| Dialogs | Modal call sites and `frontend/src/app/main/ui/modal.cljs` | `frontend/src/app/main/ui/modal.scss`, component-local dialog sheets | Modal container/overlay uses shared tokens and may sit outside the Dashboard root. | High: portal scope, overlays, z-index and keyboard dismissal. |
| Workspace root and canvas container | `frontend/src/app/main/ui/workspace.cljs` | `frontend/src/app/main/ui/workspace.scss` | `.workspace` grid holds left sidebar, viewport, and inspector; viewport/canvas uses document rendering. | Critical: do not change geometry, rendering, or document appearance. |
| Workspace toolbar | `frontend/src/app/main/ui/workspace/top_toolbar.cljs` | `frontend/src/app/main/ui/workspace/top_toolbar.scss` | Floating toolbar with tool buttons and menus; shared controls, layers and z-index. | High: positioning, tool state and hit areas. |
| Layers and Assets panels | Workspace sidebar component(s) in `frontend/src/app/main/ui/workspace/sidebar.cljs` | `frontend/src/app/main/ui/workspace/sidebar.scss` and layer-item modules | Left panel contains Layers, Assets, Tokens, pages, and layer tree. Depends on document state and panel layout. | High: scrolling, selection and document hierarchy. |
| Inspector and Properties | `frontend/src/app/main/ui/inspect/right_sidebar.cljs` | `frontend/src/app/main/ui/inspect/right_sidebar.scss`, `inspect/attributes.scss`, `inspect/styles.scss`, `inspect/exports.scss` | Right panel includes Design/Prototype/Inspect and property controls; shared forms, typography and token variables. | Critical: controls edit document values; appearance must not alter values or behavior. |
| Canvas and renderer | Workspace viewport components including `frontend/src/app/main/ui/workspace/viewport_wasm.cljs` | Workspace viewport styles and `frontend/src/app/main/ui/workspace.scss` | Renderer and document layers are separate from surrounding chrome; output feeds thumbnails and exports. | Critical: redesign excludes canvas, renderer, document state and export pixels. |

## Dashboard skin boundary

The candidate root is the `main.dashboard` element emitted by
`app.main.ui.dashboard/dashboard*`. A future opt-in attribute on this element
provides a CSS Module scope for Dashboard-owned styles. It does not cover
portaled content. The first rollout must therefore exclude menus/dialogs that
render outside the root, or establish a separately reviewed portal boundary.
Do not attach the attribute to `body`, `:root`, or the global theme class.
