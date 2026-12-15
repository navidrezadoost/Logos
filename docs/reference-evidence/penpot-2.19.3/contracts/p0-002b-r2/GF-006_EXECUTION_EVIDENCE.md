# GF-006 execution evidence

The pinned Penpot backend ran in the R2-only Compose network against the R2 PostgreSQL database. The disposable identity was generated at runtime; its address, password, registration token, and cookies are omitted.

| RPC | HTTP | Evidence |
|---|---:|---|
| `prepare-register-profile` | 200 | Registration response keys recorded; token redacted |
| `register-profile` | 200 | Profile ID recorded in result JSON |
| `get-profile` | 200 | Disposable profile loaded |
| `create-project` | 200 | Project ID recorded in result JSON |
| `create-file` | 200 | File created at `revn=0`, `vern=0`, version 67 |
| `update-file` with `add-obj` | 200 | Fresh load showed the rectangle at revision 1 |
| `get-file` from fresh client | 200 | Shape and page order persisted |
| `update-file` with `mod-obj` set x=33.5 | 200 | Fresh load showed revision 2 and x=33.5 |
| `get-file` from another fresh client | 200 | x, y, dimensions, fill, shape ID, and page order matched assertions |

All five assertions passed. PostgreSQL showed `file.revn=2`, a 793-byte `file_data` main document, and change rows at revisions 1 and 2. Exact runtime-generated IDs and the normalized reference response are in `GF-006_REFERENCE_RESULT.json`. The executable client and unabridged sanitized RPC output are `runtime/gf006.clj` and `evidence/GF006-runner.log`.

The payload was built by Penpot’s own `shape/setup-shape` helper. No expected document state was hand-written into the database or substituted for a backend response.
