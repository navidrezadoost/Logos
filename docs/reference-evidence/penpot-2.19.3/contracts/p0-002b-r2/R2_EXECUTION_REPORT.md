# LOGOS-P0-002B-R2 execution report

**Reference:** Penpot 2.19.3  
**Pinned source:** `aa12e5208136804cbf8f80870bd4f36c69bee438`  
**Result:** Persistence and native archive round trips passed for the exercised fixtures.

## CTO answers

1. **Stalled image pull bypassed?** Yes. The local digest-pinned R1 dev image ran the pinned source; no backend image pull was repeated.
2. **Backend executable?** `/opt/clojure/bin/clojure -A:dev -M -m app.main` from the pinned checkout. It was source code execution, not a standalone JAR.
3. **Built from pinned reference?** Yes. The running backend mounted the clean pinned source read-only at the recorded commit. Its dependency caches were copied from R1 into the private R2 runtime cache.
4. **Isolated PostgreSQL?** Yes. PostgreSQL 18.6 ran on the dedicated R2 network and volume; 173 main migrations completed through `0158-del-forbidden-file-library-rels`.
5. **GF-006 executed?** Yes. The actual supported RPC flow created the identity, project, file, and shape.
6. **Two revisions survive fresh reload?** Yes. `revn` progressed 0→1→2. A fresh client loaded the added shape at 1 and the x=33.5 update at 2.
7. **Stale and duplicate behavior?** A stale revision request was accepted and rebased; the response carried lagged changes. Resubmitting the same change with the same session ID was accepted again and advanced another revision. Duplicate delivery is not idempotent in this request path.
8. **Qualified operations?** `add-obj` and the tested `mod-obj` set operation are QUALIFIED for the documented paths. Five previously partial operations remain PARTIAL; 34 remain SOURCE_TRACED. No claim is made for untested payload branches.
9. **Database round trip?** Yes. The backend wrote `file_data` type `main`, backend `db` (793 bytes for GF-006), plus change records at revisions 1 and 2. Fresh `get-file` responses decoded the persisted document and matched the tested invariants.
10. **Native archive round trip?** Yes. `export-binfile` produced a `.penpot` ZIP; the supported chunk upload and `import-binfile` RPC imported it, and a fresh load preserved the shape ID and geometry.
11. **Negative and property tests?** Unknown shape reference returned 200 without creating an object; a second identity's mutation returned 404 and did not alter x. Eight seeded updates passed persistence, identity, hierarchy, ordering, attribute-preservation, and revision checks (seed 20261120).
12. **Memory use?** At final sample: backend 818.8 MiB / 1.25 GiB; PostgreSQL 37.9 MiB / 384 MiB; Valkey 4.8 MiB / 96 MiB. Host reported 1.4 GiB available; swap remained exhausted.
13. **Pinned checkout preserved?** Yes. HEAD stayed at the pinned commit and `git status --short` was empty.
14. **Existing Logos/R1 resources untouched?** Their containers remained running. R2 used its own network, volume, database, credentials, and storage directory. No protected resource was intentionally changed.
15. **First deterministic Rust geometry migration ready for authorization?** Yes, for authorization of a narrow deterministic geometry slice. No production migration was started. Broad change-operation coverage remains open.

## Acceptance gates

| Gate | Result | Evidence |
|---|---|---|
| R2-G0 | PASS | pinned commit and clean status evidence |
| R2-G1 | PASS | resource and image diagnosis |
| R2-G2 | PASS | source-built provenance and launch command |
| R2-G3 | PASS | backend and dependencies healthy |
| R2-G4 | PASS | dedicated database; migrations through 0158 |
| R2-G5 | PASS | live GF-006 RPC result |
| R2-G6 | PASS | fresh-session revisions 0→1→2 |
| R2-G7 | PASS | stale rebase and duplicate submission result |
| R2-G8 | PARTIAL | two exercised operations qualified; remainder retain readiness states |
| R2-G9 | PASS | PostgreSQL rows and backend decode via fresh loads |
| R2-G10 | PASS | native ZIP archive exported, imported, integrity-checked, and freshly loaded |
| R2-G11 | PASS | invalid shape and unauthorized mutation probes |
| R2-G12 | PASS | eight reproducible seeded persistence rounds |
| R2-G13 | PASS | GF-001–005; comparator tests; GF-006 live assertions |
| R2-G14 | PASS | source clean; protected containers remain running |
| R2-G15 | PASS | review package, evidence, and SHA-256 generated |

## Remaining limits

No controlled concurrent-writer test or runtime undo/redo test ran. The operation matrix only promotes the specific tested `add-obj` and `mod-obj` paths; it does not establish every branch of those operations.

**PERSISTENCE CONTRACT QUALIFIED**
