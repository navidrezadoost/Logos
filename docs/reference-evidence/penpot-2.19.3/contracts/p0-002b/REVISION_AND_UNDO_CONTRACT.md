# Revision and undo contract

- `revn` is an integer field in the file and the backend `update-file` request's optimistic revision guard. A successful persisted change advances authoritative history; a conflict rejects stale assumptions. Exact concurrency outcomes are unqualified in this run.
- `vern` is tracked separately by the frontend persistence queue. Pending changes for another file version must not replay onto loaded data.
- File `version` is format/schema generation. Migration IDs and feature flags are separate compatibility metadata.
- Frontend undo entries hold `undo-changes` and `redo-changes`, selection snapshots, tags, group metadata and translation marker. Transactions can accumulate multiple entries. Undo applies the inverse vector; redo reapplies the forward vector. New appended history after undo truncates the redo tail. Common `undo_stack` caps at 100; workspace history applies its own cap.
- Persisted changes and undo history are distinct. Backend change rows/revisions are authoritative history; frontend undo is optimistic editor state. A backend rejection can rollback/rebase optimistic state instead of adding an undo action.
- GF-004 proves local add → reorder → set → inverse → redo behavior through the pinned Common runtime. It does not prove DB revision increments, lagged peer changes, or concurrent conflict resolution; GF-006 is blocked.

Evidence: `common/src/app/common/data/undo_stack.cljc`; `frontend/src/app/main/data/workspace/undo.cljs`; `frontend/src/app/main/data/persistence.cljs`; `backend/src/app/rpc/commands/files_update.clj`.
