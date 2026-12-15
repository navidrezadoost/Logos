# Critical change contracts

The source-indexed matrix contains all 41 operations. The seven critical shape/page operations (`add-obj`, `mod-obj`, `del-obj`, `reorder-children`, `add-page`, `mod-page`, `del-page`) are `PARTIAL`: schema branches and processors exist in `common/src/app/common/files/changes.cljc`, but no isolated backend call verified runtime payload validation, error response, referential effects, revision impact, or duplicates. The other 34 are `SOURCE_TRACED` only. There are zero `QUALIFIED` operations.

`update-file` RPC envelope fields are source-grounded in `backend/src/app/rpc/commands/files_update.clj`; per-operation payload requirements are defined by the corresponding branch of `schema:change` in `common/src/app/common/files/changes.cljc`. See `CHANGE_OPERATION_QUALIFICATION_MATRIX.json` for per-operation source path and line.
