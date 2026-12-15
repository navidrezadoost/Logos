# Real editor regression report

Test target: the genuine Penpot Workspace served at `http://127.0.0.1:3449/`.
The run used the disposable `New File 3` in the existing Logos baseline test
project. It did not change a user document or reset the database.

| Check | Result |
|---|---|
| Real login and open Workspace | Pass |
| Create Frame and Rectangle | Pass; both are present in the reopened document |
| Rectangle dimension edit, undo and redo | Pass in the earlier P0-007 run; width changed 140 → 160, then returned to 140 after verification |
| Rectangle save and reopen | Pass in the earlier P0-007 run |
| Create Text with the `T` shortcut | Pass; full pointer gesture, content check, and save response verified |
| Create Text with the toolbar button | Pass; full pointer gesture and save response verified |
| Text creation and reload | Pass; text remains in Layers and renders on canvas |
| Change Text content and reload | Pass; `LOGOS_TEXT_PERSISTENCE_EDITED_002` reopens |
| Apply Text bold style and reload | Pass; rendered font weight remains 700 |
| Text undo and redo | Pass; undo restores the prior value and redo restores the edit; both save |
| Mixed Frame, Rectangle and Text document | Pass; all three are visible in the reopened Workspace and Layers tree |
| PNG export from this document | Pass; exported Text PNG is 254×17 RGBA |
| Rectangle PNG export from the earlier P0-007 run | Pass; two 140×90 PNG entries were exported |
| Browser JavaScript errors | None |
| Save requests | HTTP 200; header returns to `Saved` after each operation |
| Logout and session behavior | Not retested |

The earlier report of disappearing text is superseded. It came from an
incomplete Playwright interaction: the test did not establish that Penpot had
mounted the text editor, finalized the text transaction, or finished saving.
The corrected run waits for the active tool and editor, enters text, exits via
the Move tool, waits for the `update-file` response and the Workspace `Saved`
indicator, then reloads and checks both the Layers tree and rendered text.

The only browser console error during the login flow was an HTTP 400 from the
first, email-only `login-with-password` request. The subsequent password
request returned HTTP 200. No save, reload, rendering, or export error was
recorded.

Screenshots and the exported PNG are retained in `evidence/`. The corrected,
credential-free Playwright smoke script is
[`text-persistence-smoke.mjs`](text-persistence-smoke.mjs). Supply its test
account and disposable Workspace URL through environment variables. The
script supports both the `T` shortcut and toolbar selection with
`LOGOS_TEXT_TOOL=toolbar`.

See [TEXT_PERSISTENCE_DIAGNOSIS.md](TEXT_PERSISTENCE_DIAGNOSIS.md) for the
reproduction, save and database evidence, and final diagnosis.
