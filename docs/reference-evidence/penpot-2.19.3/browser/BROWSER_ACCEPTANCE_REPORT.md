# Browser acceptance report

The browser workflow used Chromium 153.0.8010.12 from Playwright 1.63.0, with a 1440x900 viewport. Sign-up, project/file creation, editing, saving, reopening, and export used visible Penpot UI controls. API traffic was observed and sanitized; no API call created or edited the design.

## Verified journey

1. Registered disposable account `[redacted disposable test account]` through Penpot's registration page.
2. Verified session retention in a new browser context. Used the profile menu to log out, then logged in again through the normal login form; login-with-password and subsequent get-profile returned 200.
3. Created `New Project 1` from the dashboard and `New File 1` from its new-file tile.
4. Opened the file. The editor displayed the drawing toolbar, Layers panel, Design inspector, and visible board canvas.
5. Created a 300x320 board, a rectangle, and text `R1 baseline`. The rectangle was moved and filled with `#ff3366`. Undo restored `#B1B2B5`; redo restored `#ff3366`.
6. Penpot showed Saved. `POST /api/main/methods/update-file` returned 200. After browser refresh and a dashboard close/reopen, the expanded layer tree contained `Board`, `Rectangle`, and `R1 baseline`.
7. Exported the board as PNG through the editor. Penpot returned 200, completed 2/2 items, and downloaded a ZIP containing `Board.png` and `Board-2.png`.

The export archive is [Board.zip](../../evidence/exports/Board.zip), 3,018 bytes, SHA-256 `49060d3c58ffe9f8a9188fdea1942d106e3b07679ee06260572f7e526d6ac6a2`. The UI had two PNG export rows, so Penpot correctly bundled both outputs in a ZIP.

## Evidence

- [Editor entry](../../evidence/screenshots/editor-entry.png), [edited board](../../evidence/screenshots/edited-objects-final.png)
- [Saved after refresh](../../evidence/screenshots/roundtrip-after-refresh.png), [saved after reopen](../../evidence/screenshots/roundtrip-after-reopen.png)
- [Logout screen](../../evidence/screenshots/logout.png), [login after logout](../../evidence/screenshots/login-after-logout.png)
- [Export complete](../../evidence/screenshots/export-complete.png)
- [UI/network acceptance trace](../../evidence/logs/acceptance-workflow.json), [save/reopen verification](../../evidence/logs/roundtrip-edit.json), [auth journey](../../evidence/logs/auth-journey-summary.json), [export record](../../evidence/logs/export-result.json)

## Non-blocking browser messages

The development server returned 404 for `/js/config.js` and served an invalid stylesheet response for `/css/ui.css`. The app's main UI stylesheet loaded and the complete workflow passed. No blocking API errors, redirect loop, missing module, WASM runtime failure, or page error occurred during the successful workflow. No placeholder files were added.
