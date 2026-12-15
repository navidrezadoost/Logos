# Logos Aurora R1-D1A — Templates Flow Implementation

- **Result:** PARTIAL — layout acceptance passed in dark and light themes;
  template import still fails during the backend's outbound TLS connection.
- **Branch:** `logos/ui-aurora-r1d1a-templates-flow`
- **Base:** `a72dc951d4dd61cfc7586cb660864d7f6f879454`
- **Implementation commit:** `de2028e6c036dfcbf8d53c38062b7b25d13e87f8`
- **Runtime:** Native Logos at `http://127.0.0.1:3449/`; no Docker

## Ownership and changes

The existing `dashboard-content*` continues to own route composition and the
single `templates-section*` instance. `projects-section*` and `files-section*`
retain their data, permissions, event handlers, and page headers. The change is
limited to SCSS in `dashboard.scss`, `projects.scss`, `files.scss`, and
`templates.scss`, plus an authenticated Playwright acceptance spec.

With Aurora enabled, Dashboard content becomes the scroll container, the
Projects and Files containers release their nested scrolling, and the existing
Templates panel follows their content in normal flow. The panel keeps its
existing instance, data, collapse preference, import handlers, focus behavior,
and keyboard controls. The CSS rules require the Aurora appearance marker.
Without that marker, the original styles and positioning still apply.

No backend, API, data model, authentication, renderer, Workspace, localization,
or global theme variable changed. The light-theme color rules were not changed;
the account's persistent theme preference was not modified.

## Geometry evidence

Measurements below came from the authenticated Chromium run at 1600×1000.
Positions are relative to the Dashboard content scroll area.

| Route and mode | Primary content bottom | Templates top / bottom | Result |
|---|---:|---:|---|
| Projects, Aurora OFF | 1000px | 752px / 996px | Original absolute panel remains at the viewport bottom. |
| Projects, Aurora ON | 17269.06px | 17285.06px / 17529.06px | Panel follows the project list with a 16px gap. |
| Project Files, Aurora OFF | 1000px | 752px / 996px | Original absolute panel remains at the viewport bottom. |
| Project Files, Aurora ON | 468.59px | 484.59px / 796.19px | Panel follows file content with a 16px gap. |

The Projects scroll area measured 17,545px for the populated test account. The
Files route was checked at 1600×1000, 1280×800, 960×720, 720×900, and 390×844.
The panel stayed after file content at every size. At 960×720, the Dashboard
scroll area measured 745px high. The 390×844 case is diagnostic only; this work
does not claim supported mobile navigation.

Screenshots and the sanitized geometry result are stored outside Git with
owner-only permissions (directory `0700`, files `0600`):

- Aurora OFF, Projects: `$HOME/.local/state/logos-penpot-native/p0-008b-browser/evidence/aurora-r1d1a/dashboard-aurora-off.png`
- Aurora ON, Projects: `$HOME/.local/state/logos-penpot-native/p0-008b-browser/evidence/aurora-r1d1a/dashboard-aurora-on.png`
- Aurora OFF, Project Files: `$HOME/.local/state/logos-penpot-native/p0-008b-browser/evidence/aurora-r1d1a/files-aurora-off.png`
- Aurora ON, Project Files: `$HOME/.local/state/logos-penpot-native/p0-008b-browser/evidence/aurora-r1d1a/files-aurora-on.png`
- Geometry, viewport, and browser error data: `$HOME/.local/state/logos-penpot-native/p0-008b-browser/evidence/aurora-r1d1a/result.json`

## Verification

Passed:

- Authenticated native D1-A Chromium test: Aurora ON/OFF, Projects and Files
  ordering, keyboard collapse, collapse persistence across reload, template
  selection, and the import preparation dialog in both modes.
- Existing authenticated Dashboard and Workspace acceptance: team and project
  navigation, rename, Drafts, Frame, Rectangle, Text, save/reload, and PNG
  export (`Board.png`). Save returned HTTP 200 with the `Saved` signal; the
  frame, rectangle, text layer, and rendered text remained after reload.
- Deployed frontend hashes matched the local build. Nginx served HTTP 200;
  backend and exporter readiness endpoints returned `OK`.
- Main and worker release builds completed with zero warnings. The native asset
  build completed. Targeted SCSS lint, Prettier checks, JavaScript syntax check,
  and `git diff --check` passed.
- D1-A browser runs recorded no page errors or console errors. The Workspace
  acceptance also recorded no page or console errors.

Served asset SHA-256 values from the native acceptance:

| Asset | SHA-256 |
|---|---|
| `/css/main.css` | `062ba7e40306b67e4849154c47d17f071de5b125b0d10ea3d0f880327c1837e6` |
| `/js/main.js` | `9e5beb465d71e877e05c7bf2688ae99651bbda0b0c6f4f8d16204a3e5fb88312` |
| `/js/main-dashboard.js` | `ef404816535e6e0f07bec839b9e0f0d73a455ec268ad6985f91a35b7930e7028` |

## C0 re-verification — 2026-11-23

The canonical checkout is now `$HOME/Documents/Github/Logos`. It retains the
same Git directory and HEAD (`6289a2c2f5a83397d9ef56b0619a0318cb2a5ad7`). The
R1-A, R1-B, R1-C1, R1-C2, R1-D0, R1-D1A, and D1-A report commits remain in its
history. `git fsck --full --no-reflogs` found no missing or corrupt objects;
it reported dangling historical objects, which remain preserved. There is one
Git worktree. The worktree was clean at relocation; this verification record
and the active path-guide updates are the only current tracked changes.
The existing `origin` config still names
`/tmp/logos-penpot-reference-p0-r1/source`; that path is absent, and the remote
config was not changed. The separate `$HOME/Documents/Github/penpot` tree has
no Git metadata, did not own the running service, and remains untouched as
reference material. The old `Logos-Penpot-Native` path is now absent.

The active native Nginx config now serves the frontend and MIME types from the
canonical root. Its config test passed and the reload kept port 3449 available.
The production main/worker and asset build passed with Node 24.22.3, Java 27,
pnpm 12.16.1, and system `rsync`. Local and served SHA-256 hashes matched:

| Asset | SHA-256 |
|---|---|
| `/css/main.css` | `062ba7e40306b67e4849154c47d17f071de5b125b0d10ea3d0f880327c1837e6` |
| `/js/main.js` | `6037071622c9868ac5051d468e4b20a40d876084f0187d5690ec5112762cb36f` |
| `/js/main-dashboard.js` | `c7bf2c30225c0dce6775175b9ba93becde6099af0b9fa55ed74ed47f40af21fd` |

The saved authenticated session remained valid. All three native Playwright
acceptance specs passed: Dashboard and Workspace acceptance, Dashboard overlay
appearance, and Templates flow. Backend and exporter `/readyz` returned `OK`,
PostgreSQL accepted connections, and Valkey returned `PONG`.

The latest Dashboard/Workspace result also confirms click and keyboard
activation, browser back/forward, HTTP 200 for each served main asset, no page
or console errors, persisted Frame/Rectangle/Text after reload, and PNG export
as `Board.png`. Its sanitized result file is
`$HOME/.local/state/logos-penpot-native/p0-008b-browser/evidence/latest-result.json`
with mode `0600`.

The separate light-theme Chromium check passed with Aurora ON and OFF. In light
theme, the Templates panel followed Projects in Aurora ON and returned to its
original absolute position in Aurora OFF. The original “Penpot Dark (default)”
profile setting was restored and verified. Screenshots and sanitized geometry
evidence remain outside Git under
`$HOME/.local/state/logos-penpot-native/p0-008b-browser/evidence/aurora-r1d1a/`.

With Aurora OFF, Chromium continued the import flow in an existing P0-008B
acceptance project. The real `POST /api/main/methods/clone-template` returned
HTTP 500 and Penpot showed its template-import error. The backend stack traces
`app.setup.templates/get-template-stream` through Java `HttpClient`; the
selected “Design tokens starter kit” source is hosted at
`raw.githubusercontent.com`. The exception is an `SSLHandshakeException`
followed by a peer connection reset, so the failure occurs during TLS
handshake before an HTTP response. The Aurora implementation commit changes
only Dashboard SCSS and its Playwright spec; it does not change the backend or
template request. This classifies the failure as an outbound source/network
dependency, not a demonstrated Aurora layout defect. A separate pre-D1-A
checkout was not created; Aurora OFF uses the original CSS behavior.

## Remaining blocker

The real clone-template operation failed with HTTP 500 in Aurora OFF. The
backend log recorded `SSLHandshakeException: Remote host terminated the
handshake` and a connection reset while retrieving the template. No successful
clone response was observed. The import implementation was not changed.

The layout slice is complete, but full D1-A acceptance remains partial until a
native template import completes. Stop here; do not begin D1-B.
