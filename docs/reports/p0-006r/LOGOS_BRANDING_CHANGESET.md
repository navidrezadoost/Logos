# Logos branding changeset

## Status: not started

R1 is gated on a passing native R0 runtime and browser baseline. Neither has
passed, so no title, product metadata, login, dashboard, editor, or export
branding was changed.

The genuine Penpot UI and styles remain unchanged at the pinned source commit.
The separate P0-006A prototype is not imported into this repository and is
not used as a style or component source.

When R0 passes, make a small reversible branding patch over the real Penpot
surfaces. Preserve MPL-2.0 and third-party notices, editor behavior, renderer
assets, and existing styles. Verify the browser title and product name across
login, Dashboard, Workspace, viewer, and export-facing pages.
