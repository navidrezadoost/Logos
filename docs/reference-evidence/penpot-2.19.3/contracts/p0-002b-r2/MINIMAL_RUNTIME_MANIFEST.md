# Minimal runtime manifest

Compose project: `logos-penpot-reference-p0-002b-r2`  
Network: `logos-penpot-reference-p0-002b-r2-net` (internal)  
PostgreSQL volume: `logos-penpot-reference-p0-002b-r2-postgres`  
Storage: filesystem at `runtime/persistence-r2/assets` inside the task runtime.

| Component | Image / command | Isolation |
|---|---|---|
| Backend | local pinned dev image; Clojure source command | own env, private network, RO source mount, R2 caches/storage |
| PostgreSQL | `postgres:18.6@sha256:e3d24f6906d0760bf4da0dae872415391ededefad23fd471c47dc53b0ddf3c42` | own database, volume, credentials, network |
| Valkey | `valkey/valkey:8.1.10@sha256:640c5e62cea04b6d6f2084232651d0cc70362d31f4f805e7be94dbed6855e8f2` | own container and network |
| RPC runner | same local dev image, short-lived Clojure process | R2 network, 640 MiB cap; test code RO |

Workers are explicitly disabled. The backend’s synchronous binfile RPC path still exported the tested archive. No host port is published for the backend. The private environment file is mode 0600 and excluded from all deliverables and the review ZIP. See `runtime/compose.yml` for the redacted, reproducible manifest.
