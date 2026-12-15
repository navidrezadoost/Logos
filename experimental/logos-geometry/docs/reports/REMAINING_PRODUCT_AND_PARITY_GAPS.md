# Remaining product and parity gaps

- IndexedDB is a single-browser local adapter; no Go API, PostgreSQL, auth,
  server backup, cross-device access, or collaboration exists.
- No Penpot archive import/export or full document compatibility claim.
- Only rectangles on one page are editable. There is no text, path, component,
  token, prototype, media, library, or nested frame workflow.
- Rotated hit testing is AABB-based, not exact polygon selection.
- Undo/redo and authoritative Penpot revision history are deferred.
- A stale tab is rejected and prompted to reload; automatic document merging
  is not implemented.
- Chromium/Linux is the browser acceptance target. Other engines, mobile input,
  browser-zoom behavior, extended memory/leak profiling, and production
  workload limits need more coverage.
- Local file data can be removed by clearing browser site data. The app's
  explicit clear action is for disposable local data; a backup/export workflow
  is not implemented.
- It is a native development proof, not a production-ready or fully branded
  design product.
