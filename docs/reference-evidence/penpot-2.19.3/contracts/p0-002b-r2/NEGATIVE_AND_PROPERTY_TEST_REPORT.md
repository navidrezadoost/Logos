# Negative and property test report

## Negative probes

- **Unknown shape ID:** `update-file` returned 200. The subsequent document contained no object at that ID. The request did not add a visible shape.
- **Unauthorized mutation:** a second disposable identity received 404 `not-found` / `object-not-found`. A fresh owner session still loaded x=44.0; the attempted x=999.0 did not persist.
- **Stale request:** accepted and rebased with intervening updates in `lagged`.
- **Duplicate request:** two identical submissions were both accepted; the final state reached another revision.

## Seeded metamorphic sequence

Seed `20261120`, 8 rounds. Each round changed x to a deterministic value and reloaded with a fresh client. Every round passed: loaded x matched, shape ID and parent stayed stable, page order stayed stable, y/width/height/fill stayed unchanged, and revision increased by one. Aggregate results and values are in `PROPERTY_RESULTS.json`; executable code is `runtime/properties.clj`.

Failures would throw with the round and failed properties. No failing examples occurred. Concurrent writers, unknown-field preservation, archive behavior, and runtime undo/redo were not covered.
