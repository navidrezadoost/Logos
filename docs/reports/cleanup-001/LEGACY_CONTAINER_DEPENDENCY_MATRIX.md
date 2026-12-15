# Legacy container dependency matrix

| Removed container | Environment | Direct mounts and dependencies before removal | Data check | Outcome |
|---|---|---|---|---|
| `7193f63e756e54b7f8525bc1b14622947fadc486cd046b80e8d6a7723129112c` | `logos-penpot-reference-p0` | Named volume `logos-penpot-reference-p0-user-data`; source bind `/tmp/logos-penpot-reference-p0/source`; dedicated P0 network | Diff contained toolchain/cache/system changes. No unique reference report, fixture, screenshot or `.penpot` file was found. Named volume and source bind retained. | Container removed by exact ID. P0 services, network, image, volume and source left intact. |
| `3842c81f6b287aafc1000463c034a661955882bea49020da557d1e44d937d6c4` | `logos-penpot-reference-p0-r1` | Named volume `logos-penpot-reference-p0-r1-user-data`; protected bind `/tmp/logos-penpot-reference-p0-r1/source`; dedicated R1 network | Diff contained toolchain/cache/system changes. Protected source is pinned and clean; evidence separately archived. Named volume retained. | Container removed by exact ID. R1 services, network, image, volume and protected source left intact. |

## Still active and intentionally retained

- P0 and R1 Postgres, Valkey, RustFS, Mailpit and LDAP services remain active on their own networks. Their storage is separate and its data is not disposable based on this task's evidence.
- R2 backend `db77ceb78d45e09db89066ddb70354851ceb3e2aca7a5c558ecbc9d856291761`, Postgres `6e4fbaaf4de3d946ce5d2110feab4c66d49b4081a555368985415b6eab63c9df` and Valkey `ffcf69b88738d47563c3d99e4a329a406e9de2737206d866d2c9b93c414414bd` remain active and healthy. Backend depends on its database and cache.
- Stopped `logos-dev-env-01-postgres` references `logos-dev-env-01-pgdata`; it has no Compose labels and its ownership/data are unknown.
- Unreferenced generic volumes `penpot_assets` and `penpot_postgres_v15` remain because their contents and ownership are unknown.

No database, cache, network, image or volume was removed.
