# Remaining resources and risks

- P0 and R1 reference infrastructure remains active: Postgres, Valkey, RustFS, Mailpit and LDAP, with dedicated networks and persistent volumes. R2 backend, Postgres and Valkey also remain active and healthy. They were not stopped or modified.
- `logos-dev-env-01-postgres` is stopped but has no Compose ownership label; `logos-dev-env-01-pgdata` remains. Its data owner and value are unknown.
- Generic unreferenced volumes `penpot_assets` and `penpot_postgres_v15` remain. Their contents were not proven disposable.
- Two main-container user-data volumes remain. The protected Penpot source is untouched.
- The obsolete `Logos-Native` checkout is retired to the desktop Trash. PID 2417369 exited, no process cwd or open handle remained, and the active checkout path is absent. Its Git bundle and 70 migrated Rust assets remain verified. Browser IndexedDB was not inspected or changed.
- Browser IndexedDB at `127.0.0.1:4174` remains uninspected and untouched.
- Cargo tests, WASM adapter tests, matrix and geometry differential suites, and WASM release build passed after migration. Rust 1.93.0 rustfmt 1.8.0-stable is installed, and both qualified crates pass `cargo +1.93.0 fmt -- --check`.
- No containers, services or Docker images were started. No unrelated process or unknown resource was changed.
