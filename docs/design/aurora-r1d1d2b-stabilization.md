# Logos Aurora R1-D1D2B — Stabilization

**Result:** The focus-ring presentation defect is fixed. The six-spec native
acceptance suite passed after the fix.
**Branch:** `logos/ui-aurora-r1d1d2b-project-preview`
**Source commit:** `c6444d1012e312431be5c589a366e3b9aa30fdf0`
**Date:** 2026-11-27

## Scope

This work stayed within Dashboard presentation and browser verification. It
changed one Dashboard stylesheet. It did not change backend, editor, routing,
state, APIs, or file-movement code. The drag diagnostic created two disposable
projects and one file in the native test database, then moved that file through
the existing UI.

## Focus-ring finding and fix

The overlay test failed in isolation and in the normal six-spec order. It
expected `rgb(195, 204, 233)` and received `rgb(247, 248, 255)`. The focused
Rename menu item matched native `:focus-visible`, but React Aria did not expose
`data-focus-visible` at the time of the check. The Aurora selector only
matched that attribute, so its focus color did not apply. The computed outline
was white with `outline-style: none`.

`projects.scss` now styles both `[data-focus-visible]` and `:focus-visible`
with the intended lavender 2px solid ring and a -2px inset. The test still
checks the same expected color. After the change, the isolated overlay test
passed, the instrumented full suite passed, and the original uninstrumented
suite passed. The final focus capture showed `rgb(195, 204, 233) solid 2px`.

## Project-card drag finding

The earlier two drag failures remain **unresolved**: their event and persisted
state were not captured at failure time, so this run cannot identify their
root cause. The current drag acceptance passed both before and after the
stylesheet fix.

A separate replay used two diagnostic projects and one disposable file. The
source card measured 268.5 by 230.6px; the destination drop area measured 593
by 292.6px. The destination center hit-tested to its own empty-project
placeholder. Chromium fired `dragstart`, `dragenter`, `dragover`, and `drop`
with the `penpot/files` data type. The `move-files` request returned 204, the
recent-files refresh and full project-file request returned 200, and the
reloaded destination preview showed the file. Read-only SQL confirmed the
file's `project_id` matched the destination after the first move and matched
the original project after a reverse replay. A separate full project view
showed the file after reload. No visual overlay blocked the target. No
file-moving code changed.

An earlier setup attempt left one empty project named
`R1D1D2B-DIAG-SOURCE-1795795880874`. It remains unchanged in the native test
environment.

## Acceptance results

| Run                                        | Result                               |
| ------------------------------------------ | ------------------------------------ |
| Overlay spec before CSS fix, isolated      | Failed on the focus color            |
| Six specs before CSS fix                   | 5 passed; overlay focus check failed |
| Overlay spec after CSS fix, isolated       | Passed                               |
| Six specs after CSS fix with focus capture | 6 passed                             |
| Final six specs, original test files       | 6 passed                             |

The final run covered Dashboard and Workspace editing, save/reload and PNG
export; cleanup and hierarchy; file cards; overlay styling; project previews;
and project-card drag/drop. Existing preview checks passed for real thumbnails,
neutral fallbacks, Drafts exclusion, Aurora OFF, light-theme isolation, and
supported widths. The runtime Aurora flag remains enabled; the tests isolate
OFF cases per page.

The prior drag failures are not reproduced in the final run. Keep their
classification as unresolved until a failure is captured with the same request,
event, and persisted-state diagnostics.

## Runtime and assets

PostgreSQL accepted connections, Valkey returned `PONG`, backend and exporter
`/readyz` returned HTTP 200, and Nginx returned HTTP 200. The existing native
services remain running. The app used the task-owned authenticated headed
Playwright Chromium harness. The Chrome extension bridge was unavailable, so
this run did not use the user's live Chrome session.

The frontend build passed. Served and local asset hashes matched:

- `css/main.css`: `44cc79aecdfac09e68ec49877d19f57283535445efe93dc197c579a8c6d77dd8`
- `js/main.js`: `05dc511003eba7a604979b72b11ec4956410bc0383267a398b31df5cc89190ef`

JavaScript and SCSS lint and format checks passed. The full frontend lint and
format commands could not run because `clj-kondo` and `cljfmt` are not installed.

Protected screenshots, logs, browser results, and SQL diagnostics are stored
outside Git at:

`$HOME/.local/state/logos-penpot-native/p0-008b-browser/evidence/aurora-r1d1d2b-stabilization-20261127/`

The existing per-project recent-file filtering and sorting cost remains a
future performance item. This work did not change it.

## Final repository state

`HEAD` remains `c6444d1012e312431be5c589a366e3b9aa30fdf0`. The working tree
contains the Dashboard stylesheet change and this report. No commit or push
was made.
