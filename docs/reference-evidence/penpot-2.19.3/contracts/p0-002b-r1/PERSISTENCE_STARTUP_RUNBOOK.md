# Persistence startup runbook

This runbook describes the isolated stack prepared for this task. It was not executed.

1. Provide a private, mode-0600 environment file with `P0R1_DB_PASSWORD`, `P0R1_S3_ACCESS_KEY`, `P0R1_S3_SECRET_KEY`, and a high-entropy `P0R1_PENPOT_SECRET`. Do not place it in the review ZIP.
2. Ensure the exact backend image digest in the runtime manifest is present locally. Confirm free memory before startup.
3. From this directory, run `docker-compose -p logos-p0-002b-r1 --env-file /path/to/private.env -f runtime-compose.yml config` and inspect the rendered service names, mounts, image digests, and loopback binding.
4. Start with `docker-compose -p logos-p0-002b-r1 --env-file /path/to/private.env -f runtime-compose.yml up -d`. Verify health checks and `http://127.0.0.1:13659/readyz`.
5. Confirm the backend migration table/version through the dedicated PostgreSQL container, then create an identity/project/file only through supported registration and RPC methods.
6. Capture sanitized RPC results and database/object listings. Never include passwords, cookies, tokens, or session IDs in evidence.
7. Run the GF-006 sequence using the new backend adapter and reload through a fresh client. Run duplicate, stale, concurrent, and negative cases on disposable files only.
8. Keep this stack isolated. Do not stop or remove any Logos or R1 service. If cleanup is later approved, target only this Compose project and named volumes.
