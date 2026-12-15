# Logos Aurora R1-D1B — Dashboard Header and Content Hierarchy

**Result:** VERIFIED on the native application with authenticated Chromium.
**Branch:** `logos/ui-aurora-r1d1b-dashboard-hierarchy`
**Date:** 2026-11-23

## Scope

The Projects overview, Project Files, Drafts, and Libraries headers now use a
shared Aurora presentation. The headers have a taller surface, clearer title
weight, consistent insets, and action groups that wrap below the title at
narrow widths. Drafts keeps its existing New File and Options controls and does
not show the project breadcrumb or pin control.

Aurora styling remains opt-in and dark-theme-only. Aurora OFF and light-theme
header styling remain unchanged. The Dashboard content grid uses a constrained
Aurora column so the horizontally scrolling Templates panel cannot expand the
page's implicit grid column. Its internal scrolling behavior remains intact.

No routes, event handlers, permissions, data, backend services, database
schema, Workspace components, or saved document structures changed.

## Geometry and visual evidence

The Dashboard content begins at x=296px after the existing navigation column.
At 1600x1000, the Aurora header is 80px high, compared with 64px in Aurora OFF.
The title and actions share the header row at desktop widths. At 960px and
720px, the action group wraps under the heading. At 720px, the Projects tab
grid also constrains its implicit column to the available content width, so
the Deleted tab remains visible. Chromium measured no document horizontal
overflow at the four supported widths.

| Viewport | Header bounds (x, y, width, height) | Action group | Heading contrast |
| --- | --- | --- | --- |
| 1600x1000 | 296, 8, 1278, 80 | x=1350, y=32 | 12.05:1 |
| 1280x800 | 296, 8, 958, 80 | x=1030, y=32 | 12.05:1 |
| 960x720 | 296, 8, 638, 112 | x=317, y=71 | 12.05:1 |
| 720x900 | 296, 8, 398, 92 | x=309, y=55 | 12.05:1 |

At the 390x844 diagnostic width, the existing fixed 296px navigation column
leaves only 94px for the content area and 68px inside the header. The header
grows to 132px and contains its wrapped action group, but the page title is
visibly constrained. This diagnostic does not change the supported-width
result; revisit it with a separate responsive-navigation scope.

Owner-only screenshots and measured geometry are stored outside Git at:

`$HOME/.local/state/logos-penpot-native/p0-008b-browser/evidence/aurora-r1d1b/`

The directory and evidence files use mode `0700` and `0600` respectively.
Evidence includes Aurora OFF and ON screenshots, the supported viewport set,
Drafts, Libraries, Project Files, and `geometry.json`.

## Acceptance

The complete native authenticated Playwright suite passed all four specs:

- Dashboard and Workspace acceptance: Projects navigation, team-scoped
  breadcrumb, browser history, keyboard activation, Drafts, project rename,
  file creation, Frame/Rectangle/Text editing, save/reload, and PNG export.
- Dashboard hierarchy acceptance: Aurora OFF/ON, supported viewport geometry,
  action wrapping, Projects, Drafts, Libraries, Project Files, contrast, light
  appearance isolation, and no browser errors.
- Dashboard overlays: menu/dialog behavior, keyboard focus, and light appearance.
- Templates flow: Aurora OFF/ON panel behavior and navigation.

The Workspace smoke recorded a successful save response (`update-file`, HTTP
200), persisted Frame, Rectangle, and Text after reload, and exported
`Board.png`. The latest result reports no page errors or console errors.

The local and served assets match:

| Asset | SHA-256 |
| --- | --- |
| `/css/main.css` | `da4f47f0d261730e8d263fafc4011055fe488fec2f185b527ad859525e62bf7e` |
| `/js/main.js` | `24ba89180ff55057e83ebf54bc8259732d669a10886048db06bc94c77875bf11` |
| `/js/main-dashboard.js` | `33cc4039d1b32b9442d93ecf6d53cfeb37a1a8c1091c56080f07b5b68a5edb5f` |

## Checks and remaining issues

- Native production frontend main and worker compilation: passed (1167 main
  files and 924 worker files, no warnings); library build: passed.
- The complete `build:app:assets` task passed with `/usr/bin` first in `PATH`,
  selecting the installed system `rsync` instead of the broken local shim.
  No scripts or wrappers changed.
- An explicit Playwright bounds assertion now checks that the wrapped action
  group stays within the header. The header grows to 112px at 960px and 92px at
  720px; both bounds pass. Aurora OFF remains unchanged.
- SCSS stylelint and SCSS/JavaScript Prettier checks: passed.
- `git diff --check`: passed.
- ClojureScript production compilation: passed as part of the production build.
- `cljfmt` and `clj-kondo` checks: unavailable because those executables are
  not installed in the native environment.
- The template clone request still has the separate outbound TLS failure
  recorded in the R1-D1A report; this Dashboard change does not alter it.
- `origin` still points to the missing temporary local path
  `/tmp/logos-penpot-reference-p0-r1/source`. It was not changed because the
  intended durable remote and its history remain unconfirmed.
