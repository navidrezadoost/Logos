# Revision and conflict reference

## Sequential updates

GF-006 produced revisions 0→1→2. Eight more seeded sequential modifications produced revisions 1→9 after the initial add; each fresh-session load observed the next revision.

## Stale update

A request submitted with `revn=0` after the file had advanced was accepted. The response reported its current revision and included earlier changes in `lagged`; a fresh reload observed revision 2 and x=44.0. The server replayed the stale operation after the recorded changes.

## Duplicate submission

The exact same `update-file` payload and session ID was sent twice. Both calls returned 200. The second call returned the first operation in `lagged`, appended another change, and advanced the final persisted revision to 4. The observed path is not idempotent under identical resubmission.

## Not run

No simultaneous two-writer race or runtime undo/redo test ran. Undo/redo remains a client history contract outside the persistence observations in this report.

Compact observed values are in `REFERENCE_NEGATIVE_RESULTS.json`; raw sanitized RPC evidence is in `evidence/negative-runner.log`.
