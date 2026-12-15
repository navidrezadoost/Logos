# GF-006 execution report

GF-006 ran against the source-built Penpot backend with a dedicated PostgreSQL database and Valkey instance. The harness used supported registration, project, file, update, and retrieval RPC methods. Runtime IDs came from actual responses and are recorded in `GF-006_REFERENCE_RESULT.json`.

| Step | Result |
|---|---|
| Disposable registration and profile | HTTP 200 |
| Create project and file | HTTP 200; initial `revn=0`, `vern=0`, format version 67 |
| Add rectangle | HTTP 200; persisted at revision 1 |
| Fresh-client `get-file` | Shape present, original geometry/fill preserved |
| Set x to 33.5 | HTTP 200; persisted at revision 2 |
| Fresh-client `get-file` | x=33.5; y=20, width=100, height=60; fill and page order preserved |

All five harness assertions passed. The actual RPC response summary, IDs, metadata, and revisions are in `GF-006_REFERENCE_RESULT.json`; full sanitized runner output is in `evidence/GF006-runner.log`. Generated email, password, registration token, and cookies are not recorded.
