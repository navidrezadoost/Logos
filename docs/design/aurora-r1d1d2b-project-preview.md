# Logos Aurora R1-D1D2B — Project Preview

**Result:** Project preview acceptance and the full native regression suite
passed.
**Branch:** `logos/ui-aurora-r1d1d2b-project-preview`
**Base:** `b3c6f72f6f52e0cd986af116050a563f1c219155`
**Date:** 2026-11-23

## Implementation

Aurora project cards now show a preview selected from the existing
`get-team-recent-files` state. The frontend already groups each team's recent
files by project and sorts each group by `modified-at`, newest first. A card
uses the first file in that order with a `thumbnail-id`, then resolves that ID
through the existing media URL helper. If no recent file has a thumbnail ID,
the card shows a neutral image icon. Drafts do not get a preview.

The preview uses the existing file thumbnail URL and image loading behavior.
It adds no API call or thumbnail-generation flow. The existing recent-file
strip, project name, file count, modified time, pin, create, options, rename,
open, drag-and-drop, and show-all behavior remain in their existing owners.
The preview is not interactive and is hidden from assistive technology because
it repeats an image already represented by the file strip.

No backend, API, schema, project data, or Workspace source changed. Aurora OFF
and the existing light theme retain the previous project presentation.

## Responsive and browser evidence

The authenticated native Chromium test used `http://127.0.0.1:3449/`. It
verified real thumbnail previews and neutral fallbacks, Drafts exclusion,
unchanged recent-file ordering, image alternatives, light-theme isolation,
project actions, keyboard menu access, file creation, drag-and-drop, and
show-all navigation. It recorded 40 rendered project previews and 10 fallback
cards in the final run. Both shared thumbnail resources had the same SHA-256
before and after the Aurora switch. The page made one normal
`get-team-recent-files` request after reload; the preview added no request.

The test checked 1600, 1280, 1186, 1180, 960, 720, and 390px viewport widths.
It displayed two columns at 1600, 1280, and 1186px, and one column at 1180px
and below. At all seven sizes, preview bounds stayed inside their project
cards. The 390px run is a containment diagnostic, not a claim of a usable
mobile Dashboard.

The focused project-card test passed. The final six-spec native acceptance run
passed all six specs, including Dashboard and Workspace save/reload/export.
An earlier run and isolated rerun had a transient Aurora menu focus-outline
mismatch (`rgb(247, 248, 255)` instead of `rgb(195, 204, 233)`); the final full
run passed that spec without changes to its menu styles. No project-preview
assertion failed.

Screenshot and protected JSON evidence are stored outside Git at:

`$HOME/.local/state/logos-penpot-native/p0-008b-browser/evidence/aurora-r1d1c-project-cards/`

The screenshot `projects-1600x1000-aurora-on.png` shows the authenticated
native page with project previews and existing recent-file strips.

## Build and source checks

- Main and worker production builds passed with Java 27; both compiled with
  zero warnings.
- The library build passed with zero warnings and errors.
- The full asset-copy pipeline passed using `/usr/bin/rsync`; no application
  build script or wrapper changed.
- Nginx returned HTTP 200 for the app, CSS, and main JS. The served
  `css/main.css` SHA-256 matched the local build:
  `14218aac21fb820d68988a8c6e3be91df786e606cc32fcc5e35a885c4a303451`.
- Prettier, Stylelint, and `git diff --check` passed.
- The repository Clojure formatter check could not run because `cljfmt` is not
  installed. The production ClojureScript build compiled the changed source.
- Browser page errors and console errors: zero in the focused project-card
  run.

## Limits

This phase does not add project descriptions, custom covers, or contributor
avatars. The approved architecture review found no supported persisted project
fields or contributor contract for those features.

R1-D1D2B acceptance is complete. The earlier focus-outline mismatch did not
recur in the final full-suite run.
