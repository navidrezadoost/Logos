# Storage round-trip results

PostgreSQL reported 173 main migrations through `0158-del-forbidden-file-library-rels`. The GF-006 file row held `revn=2`, `vern=0`, version 67. Its `file_data` row had `type=main`, `backend=db`, and 793 bytes of stored data. `file_change` contained revision 1 (530 bytes) and revision 2 (185 bytes).

The application wrote these rows through its normal update lifecycle. Subsequent `get-file` calls through fresh HTTP clients decoded the stored document. The decoded shape identity, page order, fill, x/y/width/height values matched the captured reference result. No SQL writes or direct seed rows were used.

This proves the tested database-backed encode/store/load path for this fixture. It does not claim byte-for-byte identity across internal encodings or validate every document feature. See `evidence/GF006-storage-rows.txt`.
