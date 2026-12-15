# Preserved reference evidence

A compact evidence package is stored in `docs/reference-evidence/penpot-2.19.3/` and as `docs/reference-evidence/Penpot-2.19.3-reference-evidence.tar.gz`. The archive SHA-256 sidecar verifies with `sha256sum -c`; the directory manifest also verifies. The curated package is about 174 KB compressed and contains 116 files (about 1.44 MB unpacked).

It includes the P0-006R execution report, official Penpot version and commit identity, source verification and build provenance, protected-source checks, P0-002B contract and fixture evidence, R1/R2 persistence findings, browser acceptance report and sanitized acceptance traces, and relevant checksums. The certified source remains at `/tmp/logos-penpot-reference-p0-r1/source`, pinned to Penpot 2.19.3 commit `aa12e5208136804cbf8f80870bd4f36c69bee438`; it was not modified.

Raw P0-002B-R1 and R2 review ZIPs were excluded because scans found credential-bearing Compose data and synthetic test email. Their original SHA-256 values are recorded in `contracts/SOURCE_ARCHIVE_CHECKSUMS.txt`. The included browser traces had account email and credential/session fields removed. Screenshots, account credentials, private databases, caches and raw Compose files are not included. A scan of the curated package found no email or credential-assignment patterns.

The prototype's complete Git history is preserved separately in `docs/reference-evidence/prototype/Logos-Native-cbc8161.bundle`, verified as a Git bundle. Its SHA-256 is `2328fb9c6eab3c1abdd7594d69e49ffe1407b9a05475d1d9cfeeaf04794670f1`.
