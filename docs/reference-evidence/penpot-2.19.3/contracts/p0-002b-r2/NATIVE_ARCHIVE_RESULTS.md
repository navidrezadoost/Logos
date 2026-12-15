# Native archive results

**Status: PASS for the tested fixture.** The backend `export-binfile` RPC produced a native Penpot v3 archive. The returned asset URL identified an object in the R2-only filesystem storage. The runner read that object from the dedicated R2 storage mount because the app asset gateway was not part of the minimal runtime. It then uploaded the exact bytes through Penpot’s supported `create-upload-session`, `upload-chunk`, and `import-binfile` RPC flow.

- Export RPC: HTTP 200.
- Archive: 3,452-byte ZIP, SHA-256 recorded in `NATIVE_ARCHIVE_RESULT.json`.
- ZIP integrity: all five entries passed `unzip -t`; no compressed-data errors.
- Chunk upload and import RPC: HTTP 200.
- Imported file: reloaded through a fresh client. The rectangle retained the same shape ID, type, x/y, width, and height.

The actual archive is included as `evidence/GF006-native-roundtrip.penpot`. The runner and sanitized output are under `runtime/archive.clj` and `evidence/archive-runner.log`. This qualifies only the simple rectangle fixture and v3 path; library links, assets, and other advanced archive content are not covered.
