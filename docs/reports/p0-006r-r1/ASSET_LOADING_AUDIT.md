# Asset loading audit — P0-006R-R1

Status: **NOT RUN**. The application was not served, so no browser network
trace could establish whether CSS, fonts, icons, sprites, cursors, worker,
renderer, or application assets load. No asset failures are claimed.

The pinned source contains the genuine Penpot frontend and renderer build
configuration. Static source presence does not prove asset output or browser
loading. R1 found no built Penpot renderer artifact in the recovery checkout;
the renderer requires Emscripten and a pinned Skia binary package. See
`NATIVE_TOOLCHAIN_RECOVERY.md`.

After runtime startup, capture browser network failures and console output,
then verify CSS, fonts, icons/sprites, cursors, worker, and renderer requests
against the served application.
