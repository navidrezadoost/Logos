# Aurora R0 — Visual Baseline and Regression Map

**Baseline commit:** `e9f21b8c615743959c67a91dea7cd4a880e18669`
**Application:** `http://127.0.0.1:3449/`
**Capture date:** 2026-11-21
**Appearance observed:** dark (`.default`).

## Captured states

Fresh authenticated Chromium screenshots are stored in the protected local
directory
`$HOME/.local/state/logos-penpot-native/p0-008b-browser/evidence/aurora-r0/`.
The directory has mode `0700`; PNGs and the manifest have mode `0600`. The
capture used the already-authorized session and only navigated between current
screens.

| State | Capture | Notes |
|---|---|---|
| Authenticated Team overview and project cards | `dashboard-team-projects-dark.png` | Real Team, project listing, sidebar and empty/create affordance. |
| Project file view | `project-files-dark.png` | Real project heading and file view. |
| Project context menu | `project-context-menu-dark.png` | Opened and dismissed without choosing an action. |
| Project card hover | `project-card-hover-dark.png` | Pointer hover state. |
| Project card keyboard focus | `project-card-focus-dark.png` | Focused options control; no action activated. |
| Empty project file grid | `$HOME/.local/state/logos-penpot-native/p0-008b-browser/evidence/authenticated-project-listing-1795263768207.png` | Existing authenticated R3 capture with the empty-file “Create new file” affordance. |
| Drafts | `drafts-dark.png` | Protected Drafts title and normal sidebar. |
| Workspace, Layers, Inspector and canvas | `workspace-layers-inspector-dark.png` | Genuine editor; captures panel layout, selected Page 1, and rendered document content. |
| Prior baseline Dashboard | `docs/reports/baseline-001/evidence/dashboard.png` | Previously accepted native baseline image. |
| Prior baseline Workspace | `docs/reports/baseline-001/evidence/workspace.png` and `workspace-after-reload.png` | Previously accepted edit and persistence evidence. |
| Breadcrumb interaction | `$HOME/.local/state/logos-penpot-native/p0-008b-browser/evidence/authenticated-project-listing-1795266551733.png` | Private evidence from the accepted R3 workflow. |

The private capture manifest is `aurora-r0/manifest.json`. It contains only
capture names and local paths. No credentials, cookies, session tokens, or
account data are part of the manifest.

## Coverage limits

- Light mode is supported by the current `.light` theme, but this audit did
  not toggle it: the theme choice is stored in the authorized profile. No
  light-mode screenshot is claimed.
- A disabled-control screenshot was not captured; no disabled Dashboard
  control was identified in the states visited. The authenticated P0-008B
  report covers keyboard activation and protected Drafts behavior, but that
  is functional evidence, not a visual record of every disabled state.
- The Workspace screenshot contains user-created test document content. It
  stays outside Git with owner-only file permissions.

These gaps are explicit follow-up capture items before visual comparison of
those states. Do not treat missing screenshots as proof of matching
appearance.

## Regression map

| Area | Invariant during visual work | Risk |
|---|---|---|
| Dashboard grid and sidebar | Keep current grid tracks, sidebar width, viewport behavior, overflow, and scroll positions. | High |
| Team switching and project navigation | Preserve route/team IDs, link semantics, keyboard operation, and browser history. | High |
| Project/file cards | Keep card geometry, grid/list selection, menus, thumbnails, and create behavior. | High |
| Drafts | Keep its protected title and existing actions; do not add a Projects breadcrumb or project-only controls. | High |
| Empty, loading, and permission states | Preserve each state and its existing create/import affordances. | Medium |
| Shared menus, dialogs, forms, and buttons | Preserve focus, keyboard handling, disabled/error states, overlay order, and portal behavior. | High |
| Workspace chrome | Keep toolbar, Layers, Assets, Inspector, and panel sizing and interaction intact. | Critical |
| Canvas and document output | Do not change document tokens, shape values, canvas rendering, thumbnails, saved data, or PNG output. | Critical |
| Themes | Keep `.default` and `.light` behavior. Aurora must be opt-in and removable without changing a profile's selected theme. | High |

## R0 status

The real source tree, build chain, stylesheet outputs, theme ownership,
component boundaries, high-risk selectors, live asset provenance, and an
opt-in Dashboard boundary are recorded in
[the styling audit](aurora-styling-audit.md) and
[the component matrix](aurora-component-matrix.md). No application visual or
behavior changed. A fresh authenticated native smoke run passed before R1:
one real-app Playwright acceptance test passed, including navigation, Drafts,
Workspace edits, save/reload, and PNG export. Light mode and disabled-control
screenshots remain gaps. R1 may proceed under the conditional approval, with
portaled menus and dialogs excluded.
