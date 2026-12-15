# Logos Aurora R1-D1D1 — File Card Presentation

**Result:** Verified on the native application with authenticated Chromium.
**Branch:** `logos/ui-aurora-r1d1d1-file-cards`
**Base:** `ff48364e6d1b009f82b2cfc0b583790b8338d3b1`
**Implementation commit:** `6a41ef82ae2cc2cf1ef94a118a576fda8c1803ab`
**Date:** 2026-11-23

## Scope

Aurora now presents files in Project Files as responsive cards. The grid uses
220px minimum and 320px maximum columns with the existing 24px spacing token.
Cards have a framed surface, clear filename and modified-time hierarchy,
visible Options controls, selected and focused states, and a 3:2 thumbnail
frame. The existing thumbnail component still provides the image and loading
behavior.

The new styles apply only in Aurora's dark appearance to the file grid. The
file Options menu sits beside the card's keyboard-operable button, so the card
does not contain nested interactive controls. Aurora OFF retains the existing
presentation. Light-theme styles do not match the new selectors. Project
preview cards and Libraries do not receive the file-card class. Restoring the
Dashboard's `default-project` binding also keeps the Libraries view's existing
default-project data available.

No thumbnail URL, response, revision, rendering, or lazy-loading code changed.
No backend, document data, route, or Workspace source changed. File open,
selection, keyboard, rename, Options, and context-menu event handlers retain
their existing owners.

## Responsive and visual evidence

The authenticated test checked 1600x1000, 1280x800, 960x720, and 720x900.
Rendered cards were 320px wide at each size. The first two sizes displayed
multiple columns; 960px and 720px displayed one column. The Options control
stayed within the card bounds at all four sizes, and the document did not gain
horizontal overflow.

Aurora OFF and ON screenshots, the list-mode regression screenshot, four
responsive screenshots, the 390x844 diagnostic, and `result.json` are stored
outside Git at:

`$HOME/.local/state/logos-penpot-native/p0-008b-browser/evidence/aurora-r1d1d1-file-cards/`

The same thumbnail endpoint returned the same SHA-256 before and after the
Aurora appearance switch:

`18243c0bd15d6f8b5f38c00d3a5da7bfafbe642dc2f05fbed6f365ee5075f184`

The measured image frame remained 3:2. The light-theme style comparison was
identical with and without the Aurora appearance attribute. The test recorded
zero browser console errors and zero page errors.

At 390x844, the file card is only 46px wide because the existing fixed
Dashboard sidebar leaves very little content width. The page remains 390px
wide, but this is diagnostic only and does not establish a usable mobile
layout. Mobile navigation remains a separate issue.

## Acceptance

The focused file-card acceptance and the complete native authenticated
Playwright suite passed. The six-spec suite covered Dashboard and Workspace
editing, save/reload and PNG export; Drafts behavior and deleted-tab layout;
dashboard cleanup and hierarchy; Aurora overlays; project-card previews and
drag/drop; and this file-card flow. The file-card spec also covered grid/list
mode, keyboard selection, multi-selection, file open, rename, the Options menu,
right-click context menu, Libraries isolation, and project preview isolation.

The production frontend build passed for main, worker, libraries, and assets.
JavaScript and SCSS Prettier checks, SCSS Stylelint, and `git diff --check`
passed. The main and worker ClojureScript builds compiled with zero warnings.

`cljfmt` and `clj-kondo` are not installed, so the repository's Clojure format
and lint commands could not run. The production build compiled the changed
ClojureScript successfully. No screen-reader audit or coarse-pointer browser
run was performed; action controls remain visible without hover.
