# Aurora R0 — Styling Architecture Audit

**Audited:** 2026-11-21
**Repository:** `Logos-Penpot-Native`
**Baseline:** `e9f21b8c615743959c67a91dea7cd4a880e18669` on
`recovery/full-penpot-logos-native`
**Worktree:** clean before this audit; this audit changes documentation only.

## Finding

The live Logos application is the Penpot ClojureScript frontend. Its UI uses
Rumext components, CSS Modules generated from SCSS, and the Penpot Design
System. It is not the React, TypeScript, Zustand, and Vite application named
in the older handover. No alternate frontend was selected or started.

Nginx on `127.0.0.1:3449` serves
`frontend/resources/public/index.html` from this checkout. Its `/` response
was HTTP 200. The HTML links `css/main.css`, `css/ui.css`, and
`css/debug.css`. Its files and the current `main.js` and
`main-dashboard.js` build outputs match the hashes recorded in the P0-008B
authenticated acceptance report. The existing acceptance evidence also
records byte-for-byte browser response matches for those three application
assets, with no service-worker response.

Current repository state and native service probes:

| Check | Result |
|---|---|
| Git HEAD | `e9f21b8c615743959c67a91dea7cd4a880e18669` |
| Branch and worktree | `recovery/full-penpot-logos-native`, clean before audit |
| Nginx `127.0.0.1:3449/` | HTTP 200 |
| Backend `127.0.0.1:6060/readyz` | HTTP 200 |
| Exporter `127.0.0.1:6061/readyz` | HTTP 200 |
| PostgreSQL `127.0.0.1:5433` | accepting connections |
| Valkey `127.0.0.1:6380` | `PONG` |
| Docker | Not used |

The current Nginx responses and local generated files have matching SHA-256
hashes:

| Asset | SHA-256 |
|---|---|
| `index.html` | `3f410a7de38b1be67616c4c0b0a9da3b0f1c2231e358d7cc62104501174315f1` |
| `css/main.css` | `84e37b796a7cabccd9e016f5ead5495b8f7b17370d811b2de7503e9ea42160ea` |
| `css/ui.css` | `238f043258f66e7076c31c1bae6561b9ddb5c5902ec10a9f189a8480550711c5` |
| `css/debug.css` | `da92a0814d447daa8f75a958ab1ba5dc7d25ed3bcf36f0049122a8c30c45c9c3` |
| `js/main.js` | `e380a47e861406315519ae8610e1495a4bc119833c2b56ddc97587f607ef651d` |
| `js/main-dashboard.js` | `f6799f99eccf2b82c7e2606d7cf77f9a6f2906543418cd9cc1316948e32c496a` |
| `js/worker/main.js` | `e8b9c19a8252bd2e4b2000cf3266f4b02e50c333f5ea1a98e7ca8b58e7a3e84c` |

These hashes identify the artifacts served now; the earlier hashes in the
runtime architecture report describe its earlier acceptance snapshot.

See [native runtime architecture](../architecture/NATIVE_RUNTIME_ARCHITECTURE.md)
and [P0-008B acceptance](../reports/p0-008/BREADCRUMB_IMPLEMENTATION.md)
for process ownership, configuration, hashes, and the full authenticated
workflow result.

## Stylesheet dependency graph

```text
frontend/resources/styles/main-default.scss
  ├─ reset, color definitions, fonts, animations, highlight, Storybook
  ├─ common/refactor/themes.scss
  ├─ common/refactor/design-tokens.scss
  ├─ common/base.scss
  └─ main partial text styles

frontend/src/**/*.scss
  ├─ app/main/ui/ds/**/*.scss       ─┐
  ├─ app/main/ui/components/**/*.scss ├─ Sass Embedded
  └─ other app SCSS modules          ┘  + PostCSS Modules + Autoprefixer
                                         └─ concatenated main.css

shared UI package build ─────────────────── ui.css
debug.scss ───────────────────────────────── debug.css
```

`frontend/scripts/_helpers.js` scans SCSS under `frontend/src`; it compiles
the global entry without CSS Modules and compiles each component file with
modules enabled. `frontend/scripts/_worker.js` applies PostCSS Modules and
Autoprefixer. Module class names include the source path, file, and selector
(for example, the dashboard file's selectors are distinct from the sidebar's
selectors). The build concatenates the results into
`frontend/resources/public/css/main.css` from `build-app-assets.js`. Do not
hand-edit this generated file.

The dashboard uses `stl/css` from `app.main.style` to refer to those generated
module names. The current runtime `index.html` does not link `ds.css`; that
file is a separate Design System/storybook output. The live page links
`ui.css`, which the shared UI package Vite build copies from `dist/ui.css`.
The build emits `debug.css` only in debug mode; the current development page
links it. These outputs have different build ownership and must not be
treated as interchangeable.

## Theme and token ownership

- `frontend/src/app/util/theme.cljs` resolves profile or system theme and sets
  the global `.default` (dark) or `.light` class. `app.main.ui` initializes
  this from the active profile. Workspace's File menu can change the stored
  theme, so theme experiments during a visual audit would alter profile state.
- `frontend/src/app/main/ui/ds/colors.scss` defines the semantic color
  variables for `.default` and `.light`, including foreground, background,
  accent, overlay, canvas, and shadow colors.
- `frontend/resources/styles/common/refactor/design-tokens.scss` maps those
  values into legacy component variables such as `--panel-background-color`,
  `--panel-border-color`, and `--app-background`; it also contains many
  component-specific semantic variables.
- `frontend/src/app/main/ui/ds/spacing.scss` defines global `--sp-*` spacing
  values. `_sizes.scss` provides Sass size values. `_borders.scss` provides
  Sass radius and border-width values. `elevations.scss` defines a shared
  shadow custom property.
- Typography is owned by the fonts foundation and
  `frontend/src/app/main/ui/ds/typography.scss`; component styles use DS
  typography mixins. These foundations are shared across the dashboard,
  dialogs, Workspace, and other screens.
- Dashboard and Workspace roots consume the same semantic variables. The
  document canvas is `--color-canvas`; shapes, text, thumbnails, and exported
  pixels are document content and are not part of a UI skin.

## Global selectors, overrides, and risk

Global `:root`, `.default`, and `.light` declarations provide the shared
theme/token context. `common/refactor/design-tokens.scss` also defines broad
legacy component variables, and `common-dashboard.scss` is imported by
multiple Dashboard component sheets. Generic utility and component styles,
portaled menus/dialogs, and the broad Workspace root are shared boundaries.
Changing these globally can affect screens outside the Dashboard.

The high-risk global selectors and local shell selectors are:

- Global: `:root`, `.light`, `.default`, `#app`, and `body` (reset/base).
- Dashboard modules: `.dashboard`, `.dashboard-content`, and the scoped
  `.dashboard-container` variants in `files.scss`, `projects.scss`, and other
  Dashboard views. CSS Modules give each local class a generated path prefix,
  but changing their layout still affects the owned shell or screen.
- Shared Dashboard styles: selectors emitted by
  `common/refactor/common-dashboard.scss` and the legacy token mappings in
  `common/refactor/design-tokens.scss`.

The main specificity and boundary risks are:

1. Editing `.default`, `.light`, `:root`, or semantic token mappings changes
   shared app chrome and can affect Workspace and dialogs.
2. Styling generic legacy classes or selectors from
   `common/refactor/common-dashboard.scss` can affect multiple Dashboard
   views.
3. Menus and dialogs can render in a portal outside the Dashboard DOM root;
   inherited scoped variables may not reach them.
4. Overriding `--color-*` or `SemanticToken` values risks changing styles
   driven by the design document. This must not be used to recolor the editor
   canvas or exported artwork.
5. Layout selectors control fixed dashboard columns, panel widths, overflow,
   and Workspace grid tracks. R1 must leave these rules and all geometry
   unchanged.

The safest opt-in boundary for a later Dashboard-only change is the existing
`main.dashboard` component root. Attach a `data-logos-appearance="aurora"`
attribute there only when the opt-in is enabled. Add component-module rules
that descend from that root and use new, prefixed `--logos-ui-*` variables;
assign those variables directly to Dashboard-owned visual properties. Do not
override `.default`, `.light`, `:root`, design tokens, or `SemanticToken`
values. Keep portaled menus and dialogs outside the first scope until a
separate safe portal boundary is established. Removing the root attribute
must restore the existing appearance.

## Runtime visual evidence

See [the baseline and coverage matrix](aurora-baseline.md) and
[the component matrix](aurora-component-matrix.md). Screenshots were taken
from the existing private authenticated session. The capture used navigation
only and did not change profile settings or document content. The screenshot
directory and manifest live outside Git with owner-only permissions under
`$HOME/.local/state/logos-penpot-native/p0-008b-browser/evidence/aurora-r0/`.

R0 made no changes to application source, CSS, markup, icons, generated
assets, routing, or services. The screenshot capture itself only navigated;
the later acceptance smoke intentionally wrote to its disposable test file.
No build was run; the deployed asset hashes and earlier native acceptance
results are recorded above and in the linked reports. After technical review,
the existing authenticated native Playwright acceptance smoke was run once
more before R1: **PASS**, 1 test.
It verified Dashboard and team navigation, Drafts protection, opened a
disposable Workspace, saved Frame/Rectangle/Text edits, reloaded them, and
exported PNG. The result and screenshots are in the protected local
P0-008B evidence directory. The smoke did not rebuild assets.
