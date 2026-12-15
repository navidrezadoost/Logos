# Persistence startup runbook

1. Confirm the pinned source is clean and at `aa12e5208136804cbf8f80870bd4f36c69bee438`.
2. Confirm the local dev image and dependency caches exist. Do not pull a backend image.
3. Keep `private.env` local and mode 0600; never add it to the review package.
4. Validate Compose using the R2 project and env file: `docker-compose -p logos-penpot-reference-p0-002b-r2 -f runtime/persistence-r2/compose.yml --env-file runtime/persistence-r2/private.env config --quiet`.
5. Start only R2 services: `docker-compose ... up -d --wait postgres valkey backend`.
6. Check backend readiness at `http://localhost:6060/readyz` from inside the backend container and check PostgreSQL/Valkey health.
7. Run the GF-006, conflict, and property clients as short-lived `rpc-runner` containers. Do not execute the client JVM inside the backend container.
8. Capture logs with stdout/stderr redirected to files. Store only sanitized test evidence.
9. Inspect R2 database rows with read-only `SELECT` queries.
10. Check source status, R1/R0 container state, resource use, and ZIP contents before delivery.

R2 had no host-published backend port; a host-side curl is not a readiness test. Compose healthcheck uses `/readyz` inside the backend container. The active local env file is intentionally omitted from this package.
