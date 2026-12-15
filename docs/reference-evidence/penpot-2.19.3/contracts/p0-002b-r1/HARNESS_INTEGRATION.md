# Harness integration

The external compatibility harness in `runtime/compatibility/` now uses exact-by-default, category-aware numeric comparison. Adapter invocation and candidate/reference roles remain extensible. The 11 Python unit tests and 10 comparator self-tests pass. The pinned Common reference runner passes GF-001 through GF-005; GF-006 reports blocked. No test contacted the existing R1 backend. Full outputs are included in this package.
