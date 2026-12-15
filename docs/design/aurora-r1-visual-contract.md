# Aurora R1-A — Dashboard Surface Visual Contract

## Purpose

This gate adds an opt-in application skin to the existing Penpot-derived
Dashboard. It does not change the editor, user document data, or shared theme
system.

## Preview activation

The Dashboard reads the existing `app.config/flags` value. The preview is off
unless `penpotFlags` includes `enable-logos-aurora-preview`. In a native
development runtime, set that value in the local
`frontend/resources/public/js/config.js` configuration and reload the app.
Do not commit that local runtime configuration. The preview does not add
profile, local-storage, or router state.

The Dashboard root alone receives
`data-logos-appearance="aurora"`. Aurora rules also require `body.default`,
so a light-theme profile receives the original appearance even if the preview
flag is present. The root attribute is removed when the flag is absent.

## Palette and ownership

Dashboard-local custom properties are declared in `dashboard.scss`:

| Property | Value | Initial use |
|---|---|---|
| `--logos-ui-shell` | `#262A4B` | Dashboard root background |
| `--logos-ui-sidebar` | `#222640` | Sidebar background |
| `--logos-ui-surface` | `#2A2F58` | Sidebar hover and project metadata surface |
| `--logos-ui-raised` | `#2E325C` | Selected sidebar item and project row |
| `--logos-ui-border` | `#40466F` | Existing shell and section borders |
| `--logos-ui-text` | `#F7F8FF` | Project title and selected navigation text |
| `--logos-ui-muted` | `#C3CCE9` | Project metadata and hovered navigation text |
| `--logos-ui-blue` | `#315FD8` | Reserved for a later approved control state |
| `--logos-ui-violet` | `#6830ED` | Reserved for a later approved control state |
| `--logos-ui-coral` | `#C9365B` | Reserved for a later approved control state |
| `--logos-ui-shadow` | `0 12px 32px rgb(10 12 35 / 20%)` | Existing project row surface |

`dashboard.scss`, `sidebar.scss`, and `projects.scss` each style only classes
owned by that module. They share variables through normal inheritance from
the Dashboard root. No module targets another module's generated class name.
Every changed property has its previous value as the CSS variable fallback or
remains governed by the original declaration when the opt-in selector does
not match.

## Scope and invariants

- Only the Dashboard root, sidebar, and existing project rows change surface
  colors, existing border colors, shadow, or border radius.
- The profile's `.default` and `.light` theme values remain unchanged.
- Project row border radius changes only corner rendering; it does not change
  dimensions or hit areas.
- No grid tracks, width/height, padding/margin, position, overflow, z-index,
  pointer events, icon data/dimensions, or keyboard handlers change.
- Shared Design System controls, CSS Modules outside these three files,
  portaled menus/dialogs, Workspace, canvas, renderer, thumbnails, document
  tokens, saves, and exports remain outside R1-A.
- Removing the root attribute immediately restores the previous declarations.

## Acceptance evidence

Evidence is stored outside Git with owner-only permissions under
`$HOME/.local/state/logos-penpot-native/p0-008b-browser/evidence/aurora-r1/`.
`dashboard-off.png` and `dashboard-on.png` show the same authenticated
Dashboard state at 1600×1000. `visual-check.json` records the computed shell and
sidebar colors, identical layout snapshots, light-theme comparison, rollback,
flag activation, and browser errors.

| Check | Result |
|---|---|
| Preview disabled by default | Pass; root attribute absent |
| Existing native acceptance | Pass; 1 Playwright test, including project navigation, keyboard/history, rename, Drafts, Workspace, save/reload, and PNG export |
| Aurora palette | Pass; shell `rgb(38, 42, 75)`, sidebar `rgb(34, 38, 64)`, and border `rgb(64, 70, 111)` observed with the root attribute |
| Geometry | Pass; same-page off/on bounding boxes, scroll dimensions, and computed layout properties match |
| Light theme | Pass; same-page enabled/disabled computed styles and geometry match after a DOM-only theme override; no profile theme write |
| Rollback | Pass; removing the root attribute restored the original computed styles and geometry immediately |
| Preview flag | Pass; isolated browser config override added the root attribute; the server config was not changed |
| Browser errors | Pass; no page errors in the visual check; the authenticated acceptance run also recorded no page or console errors |
| Main/worker build | Pass; 1,167-file main and 924-file worker release builds, zero warnings |
| Libraries/CSS assets | Pass; libraries build had zero warnings/errors; Sass/assets completed. Font preview reported 12 glyph-fallback fonts, as expected by its runtime fallback list |
| Served CSS | Pass; Nginx `/css/main.css` SHA-256 matches local output: `41955e19dcbeb450b995ec11e3cde64a5934f4d0a377ac5e489c0e3c484ce16a` |
| Served JS | Pass; authenticated run recorded `/js/main.js` `37fcd7556225fa4cdd644a9aec27794176e48ef402d72a653f983eb7df7bde88` and `/js/main-dashboard.js` `c6f406087193af42ab027ef6c1b36fd3d20a334fdbb8a6c8d78425f3820986fc`, both HTTP 200 and not served by a service worker |
| Formatting/CI | Partial; `./scripts/ci frontend` could not run lint and format because `clj-kondo` and `cljfmt` are unavailable. Its frontend test task also requires `/opt/emsdk/emsdk_env.sh`; existing WASM output was preserved. The ClojureScript release build and SCSS asset compilation passed. |

The selected project title and navigation text use the high-contrast text
values above. Aurora adds no new essential border or icon indicator; the muted
surface border is decorative separation between existing regions.

The native acceptance run verified the genuine editor workflow: the test opened
the Workspace, created and persisted a frame, rectangle, and text, reopened the
file, and exported a PNG. Those checks ran with the preview disabled so the
Workspace received no Aurora styles. Do not infer a pass from compilation
alone.
