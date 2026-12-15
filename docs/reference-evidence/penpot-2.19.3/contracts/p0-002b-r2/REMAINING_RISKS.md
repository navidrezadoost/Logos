# Remaining risks

- The native archive round trip qualifies only a simple rectangle fixture. Library links, embedded media, and advanced binfile cases remain untested.
- No two-writer concurrent race ran.
- Undo/redo was not exercised through a running editor; only persisted change behavior was measured.
- Only two of 41 change operations are now qualified, and only for the exact paths in the matrix.
- Duplicate `update-file` submission is not idempotent in the observed identical-session test. Callers must not assume deduplication.
- Unknown shape references are accepted with HTTP 200 and do not create a visible object in this observed path; other malformed payloads were not tested.
- The runtime uses source execution from a dev image rather than a standalone release artifact. The environment is isolated and reproducible from local artifacts, but not a production-image comparison.
- Host swap remained exhausted; resource limits prevented the R2 backend from disrupting the protected stacks, but the host had limited headroom.
- No production Rust, Go, or React migration code was started.
