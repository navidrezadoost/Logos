# Revision contract

## Source-traced behavior (not live-qualified)

`backend/src/app/rpc/commands/files_update.clj` defines `update-file` with required `id`, `session-id`, nonnegative `revn`, and nonnegative `vern`; changes are optional vectors of `app.common.files.changes/schema:change`. The handler rejects `vern` mismatch as `:vern-conflict` and rejects only incoming `revn` greater than stored revision as `:revn-conflict`. Thus a lower stale `revn` is not rejected at this guard; the handler loads current file and processes the submitted changes. This does not establish actual rebase/conflict outcomes.

`update-file` runs in a database transaction, takes a file lock, and persists through `bfc/update-file!`. The stored `revn` and returned lagged changes depend on the update path in the same source file. Sequential, stale, duplicate, concurrent, and fresh-client reload effects remain **unverified at runtime**.

Undo/redo source boundaries require further client/server execution; no undo claim is qualified here.
