# Logos resource inventory

Snapshot captured after removal of the two obsolete stopped main containers on 2026-11-20. Container IDs are full IDs. No Docker container was started during this cleanup. Pre-removal details are in `evidence/docker-inventory-before.json` and `evidence/docker-ps-before.txt`.

| Resource | Ownership / purpose | Status and dependencies | Data uniqueness | Action |
|---|---|---|---|---|
| `7193f63e756e54b7f8525bc1b14622947fadc486cd046b80e8d6a7723129112c` `logos-penpot-reference-p0-main` | P0 reference development main | Stopped, exited 137, OOMKilled false; used P0 user-data volume and P0 source bind | Writable layer inspected; no unique reports, fixtures, screenshots, or `.penpot` files found | REMOVE; exact ID removed, no force |
| `3842c81f6b287aafc1000463c034a661955882bea49020da557d1e44d937d6c4` `logos-penpot-reference-p0-r1-main` | R1 reference development main | Stopped, exited 137, OOMKilled false; used R1 user-data volume and protected source bind | Writable layer inspected; source and volume remain | REMOVE; exact ID removed, no force |
| P0/R1 service containers | Postgres, Valkey, RustFS, Mailpit and LDAP for reference environments | Active; endpoints on dedicated P0/R1 networks and unique data volumes | Databases/object stores and mail/test state not disposable based on current evidence | KEEP |
| R2 containers `db77ceb…`, `6e4fba…`, `ffcf69…` | P0-002B-R2 backend, PostgreSQL and Valkey | Active and healthy; R2 backend depends on DB/cache; separate network and PostgreSQL volume | Persistence/contract state is current evidence | KEEP |
| `logos-dev-env-01-postgres` | Old Logos dev Postgres | Stopped, exited 0; no Compose project label; volume `logos-dev-env-01-pgdata` | Contents and current owner unknown | UNKNOWN; keep |
| `penpot_assets`, `penpot_postgres_v15` | Generic Penpot named volumes | No current container reference observed | Contents/ownership unknown | UNKNOWN; keep |
| `logos-penpot-reference-p0-user-data`, `logos-penpot-reference-p0-r1-user-data` | Main container home volumes | Both still exist after container removal; no active container reference | User data not audited for deletion | KEEP |
| P0/R1/R2 networks | Environment-specific bridge networks | Active reference services still attach to these networks | Dedicated and live | KEEP |
| Penpot, Postgres, Valkey, RustFS, Mailpit, LDAP images | Shared runtime images | Active containers and/or other project references remain | Shared layers | KEEP |
| `redis-container`, `mysql-container`, generic Mongo/Postgres containers | Unrelated local services | Active/stopped; no verified Logos ownership | Unknown / unrelated | KEEP |
| Prototype checkout `~/Documents/Github/Logos-Native` | P0-006A technical prototype | Retired to desktop Trash after PID 2417369 exited; active path absent | Git bundle and 70 migrated assets verified; IndexedDB untouched | RETIRED |
| Browser IndexedDB for `127.0.0.1:4174` | Browser-origin storage | Not inspected or modified | Unknown, user data may exist | KEEP |
| Protected source `/tmp/logos-penpot-reference-p0-r1/source` | Certified Penpot 2.19.3 checkout | Commit `aa12e5208136804cbf8f80870bd4f36c69bee438`; clean at pinned tag | Protected baseline | KEEP unchanged |

Post-removal Docker snapshot: 18 containers total, 15 active; 22 images, 11 active; 30 volumes, 21 referenced; 14 networks including built-ins. `docker system df` reports no meaningful container reclaimable space after exact removals. No global Docker cleanup ran.
