# Conflict and rebase reference

| Case | Source trace | Runtime result |
|---|---|---|
| Incoming revision greater than stored | `update-file` raises validation `:revn-conflict` | Not executed |
| Incoming revision below stored | Not rejected by the explicit revision guard; changes proceed into processing | Not executed; no rebase guarantee inferred |
| Version mismatch | Raises validation `:vern-conflict` | Not executed |
| Two clients updating same file | File-level transaction lock is taken | Not executed; final merge/overwrite outcome unknown |

Source path: `backend/src/app/rpc/commands/files_update.clj` around schema and `::update-file` handler.
