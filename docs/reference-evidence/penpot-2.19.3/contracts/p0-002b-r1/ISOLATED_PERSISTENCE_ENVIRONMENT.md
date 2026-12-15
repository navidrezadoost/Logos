# Isolated persistence environment

Status: **BLOCKED before startup**. The official amd64 backend manifest was resolved to `sha256:bf10f878d30a3eeaa1ed06a7380471462723a1915fe71f128b474bd903e5f248`, but the digest-pinned pull made no layer progress for 262 seconds. The pull was stopped. No project, containers, network, volumes, database, or test identity were created.

The source is clean at `aa12e5208136804cbf8f80870bd4f36c69bee438`. The isolated Compose definition is `runtime-compose.yml`; it declares unique container names, a private project network, separate PostgreSQL and RustFS volumes, Valkey, and a loopback-only backend port. It was not started because the backend image was not available locally and host preflight showed approximately 2.4 GiB available RAM with swap exhausted.

No data or credentials were copied from the existing R1 runtime. Consequently there is no live migration, readiness, account, file, Postgres, or object-storage evidence.
