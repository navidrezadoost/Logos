# Logos Aurora R1-D1C — Responsive Project Cards

**Result:** VERIFIED on the native application with authenticated Chromium.
**Branch:** `logos/ui-aurora-r1d1c-project-cards`
**Date:** 2026-11-23

## Scope

Aurora project listings now present each existing project row as a raised,
responsive card. Project names use the 20px title style; file counts and
modified times use 12px metadata. Pin, New File, and Options actions remain
visible, and the Options menu supports keyboard activation. Existing project
items still own their data, events, routes, permissions, and drag/drop behavior.

The card wrapper is structural markup. Recent-file preview components and
their source URLs are unchanged. Aurora OFF retains the existing layout through
`display: contents`. No data model, backend, route, or document structure
changed.

## Responsive and visual evidence

The two-column breakpoint uses the Dashboard content container, not the full
viewport. The grid uses the existing 24px `--sp-xxl` gap token. Two columns
require at least 864px of content width: two 420px cards plus the 24px gap.
Below that width, the cards use one column. The 864px threshold keeps the
minimum card width explicit and avoids a narrow two-column state.

| Viewport | Content width | Columns | Card width |
| --- | ---: | ---: | ---: |
| 1600x1000 | 1278px | 2 | 627px |
| 1280x800 | 958px | 2 | 467px |
| 1186x800 | 864px | 2 | 420px |
| 1180x800 | 858px | 1 | 858px |
| 960x720 | 638px | 1 | 638px |
| 720x900 | 398px | 1 | 398px |

At the 390x844 diagnostic width, the existing fixed 296px sidebar leaves only
68px inside the Dashboard content. The card content is visibly constrained.
This width remains diagnostic only; mobile navigation is outside this slice.

Authenticated Chromium screenshots and `geometry.json` are stored outside Git
at:

`$HOME/.local/state/logos-penpot-native/p0-008b-browser/evidence/aurora-r1d1c-project-cards/`

The test verifies Aurora OFF/ON rendering, title and metadata styles, preview
source preservation, exact thumbnail-response SHA-256 equality across the
appearance switch, and 3:2 preview canvases. It compares light-theme card
styles and accessible project headings/control names between Aurora OFF and
ON. It checks grid tracks, gap, card intersections, action containment,
variable card heights, and a long project name.

Disposable-project browser checks cover project opening and rename through the
existing native suite, pin/unpin with state restoration, the Options keyboard
menu, the right-click context menu, the card New File action, moving a file
onto another project card, and Show all files navigation. The move succeeded:
the test file left its source project and appeared in the destination. Show all
files was available and opened the matching project. The Workspace regression
passed; no Workspace source files changed.

The pre-D1-C Aurora OFF screenshot was compared with the new screenshot at
1600x1000. Both retain the original one-row project listing and preview layout.
The structural wrapper is `display: contents` when Aurora is off, and the
accessible project headings and labeled controls remain equal across modes.

## Acceptance and checks

- All five native authenticated Playwright specs passed. This includes the
  Dashboard/Workspace flow, hierarchy, overlays, project cards, and Templates.
- Production main, worker, library, and asset builds passed before acceptance.
- SCSS stylelint, JavaScript/SCSS Prettier, and `git diff --check` passed.
- The repository Clojure formatting script could not run because `cljfmt` is
  not installed in the native environment. The production build compiled the
  modified ClojureScript successfully.
- No page errors or browser console errors were recorded by the card test.
- The test account had projects both below and above the preview limit. The
  “Show all files” navigation was exercised where the control was available.
