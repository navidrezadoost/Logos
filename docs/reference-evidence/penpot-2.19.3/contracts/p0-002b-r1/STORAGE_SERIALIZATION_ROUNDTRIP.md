# Storage and serialization round trips

No round trip ran. Source code identifies the file persistence flow through `app.binfile.common/insert-file!`, `get-file`, `file->response`, and `update-file!`; `backend/src/app/rpc/commands/files_update.clj` also writes revision/change rows. No dedicated PostgreSQL schema was initialized, no rows/fragments were observed, and no S3 object was created. Database/object encoding, pointer/fragment representation, and reload equivalence remain unqualified.
