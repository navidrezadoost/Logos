# Text persistence diagnosis

**Status: LOGOS TEXT PERSISTENCE QUALIFIED**
**Date:** 2026-11-21
**Application:** Genuine Penpot Workspace at `http://127.0.0.1:3449/`
**Repository baseline:** `bc0ecea8afc1d158cf393287ca9722cb1c0102f9`

## Finding

The reported text loss was a browser automation failure. The application did
not lose a committed Text object. The earlier browser flow did not prove that
the text editor had opened, did not prove that the edit had finalized, and used
a fixed wait instead of waiting for persistence to finish.

The successful flow selected Text through the `T` shortcut and, in a separate
run, through the toolbar. Both runs used a real pointer down, move, and up
sequence. They waited until Penpot exposed its contenteditable editor, typed a
distinct value, and clicked the Move tool to end the edit. Each `update-file`
request returned HTTP 200. The header then showed `Saved`. After a page reload,
the Text object remained in Layers and its content remained rendered on the
canvas.

No product source change was needed. The certified Penpot renderer, document
format, backend, and database schema remain unchanged.

## Reproduction and controls

The run used the disposable `New File 3` in the existing Logos baseline test
project. It created a 350×300 Frame and a 105×65 Rectangle inside it, then
created Text on the same page. The Frame, Rectangle, and Text all remained in
the document after reopening it.

Text acceptance covered these actions:

1. Create `LOGOS_TEXT_PERSISTENCE_CHECK_001` through the actual Text tool.
2. Confirm the editor contains that value and the Layers tree names the shape.
3. Click Move to blur and finalize the editor.
4. Wait for the `update-file` response and the header's `Saved` state.
5. Reload and confirm the text in Layers and on canvas.
6. Enter the text editor through the Layers row and Enter. Change the value to
   `LOGOS_TEXT_PERSISTENCE_EDITED_002`, save, and reload.
7. Apply bold with Ctrl+B. The rendered SVG reports `font-weight: 700` after
   save and after reload.
8. Undo the content edit and verify the original value. Redo it and verify the
   edited value. Both operations return to `Saved` and survive the final reload.
9. Export the Text object from Penpot. The downloaded artifact is a valid
   254×17 RGBA PNG.

The final mixed-document screenshot shows the Frame, nested Rectangle, and
edited Text together in the full Workspace. See
[`evidence/mixed-document-after-reload.png`](evidence/mixed-document-after-reload.png).

## Evidence across boundaries

- Browser state: the contenteditable contains the typed value before exit; the
  Layers tree and rendered SVG contain the committed value after reload.
- Network: Text creation, styling, content edit, undo, redo, and both tool
  selection smoke runs received HTTP 200 from
  `/api/main/methods/update-file`.
- Save completion: each measured operation took about 4.5 seconds to receive
  its update response. The Workspace header then showed `Saved`.
- Database: read-only inspection of the test file reported revision 10,
  version 67, and a 1,894-byte `main` record in the `db` backend. The serialized
  document payload was not read. The current `file_change` table has no active
  rows for this file; the file data record remains present.
- Runtime: PostgreSQL accepted connections; Valkey returned `PONG`; the real
  Workspace, backend, and exporter remained bound to their task-owned loopback
  ports. No page errors occurred during editing or reopening.
- Export: the PNG passed file identification as a 254×17, 8-bit RGBA image.
  Its SHA-256 is recorded in `evidence/SHA256SUMS.txt`.

The first email-only request in the email-first login flow returned HTTP 400;
the following password request returned HTTP 200. No other browser console
error or failed save was observed.

## Corrected acceptance script

[`text-persistence-smoke.mjs`](text-persistence-smoke.mjs) runs the corrected
headed Chromium create/save/reload workflow. It does not include credentials or
hard-coded account details. Set `LOGOS_TEST_EMAIL`, `LOGOS_TEST_PASSWORD`, and
`LOGOS_TEST_WORKSPACE_URL` to a disposable account and test file. Set
`LOGOS_TEXT_TOOL=toolbar` to choose the toolbar instead of the `T` shortcut.
The script checks the actual `update-file` response and `Saved` indicator; a
sleep alone cannot pass the save check.

## Changes and remaining risks

No frontend, backend, renderer, common, or database source changed. This task
adds the diagnosis, updates the earlier acceptance report, and retains browser
screenshots plus the exported PNG. The older baseline acceptance report now
records Text persistence as passing.

Known registration mail and independent renderer rebuild limits remain in
their existing reports. They did not affect this Text persistence run.
