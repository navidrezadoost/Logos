# P0-010A native data safety and recovery qualification

Recorded 2026-11-30. Scope: qualify an independently restorable backup of the
running native Logos data before the first Organization schema migration. No
Organization table, migration, authentication change or UI work was created,
and nothing was pushed.

Result: **LOGOS P0-010A RECOVERY VERIFIED**. Details, limits and remaining risks
follow.

## 1. Git state

| Item | Value |
|---|---|
| Branch | `logos/ui-aurora-r1d1d2c-file-explorer` |
| HEAD | `5aa06edcf8d072c01ae25bbf75c4ca361f65047c` |
| Verified commit | `5aa06edcf8` exists and is HEAD |
| `./scripts/check-commit --commit 5aa06edcf8` | exit 0, all checks passed |
| Identity | `navidrezadoost <navidrezadoost07@gmail.com>` |

Commit scope (6 files, task-owned P0-008C-R3 harness repair only):
`docs/reports/p0-007/png-content.mjs`,
`docs/reports/p0-007/text-persistence-smoke.mjs`,
`docs/reports/p0-008/P0-008C-R3-BASELINE.md`,
`frontend/playwright/ui/specs/logos-native-acceptance.spec.js`,
`frontend/playwright/ui/specs/logos-native-project-cards-acceptance.spec.js`,
`frontend/playwright/ui/specs/logos-native-undo-redo-acceptance.spec.js`.

The worktree is not clean. Staged architecture documents
(`docs/architecture/CANONICAL_REPOSITORY_RECONCILIATION.md`,
`LOGOS_ACCESS_CONTROL_ADR.md`, `LOGOS_BRANCH_VERSION_REVIEW_ADR.md`,
`LOGOS_MIGRATION_IMPACT_REPORT.md`, `LOGOS_ORGANIZATION_PROJECT_DOMAIN.md`,
`LOGOS_PRODUCT_DECISION_LEDGER.md`, `LOGOS_SOURCE_OF_TRUTH.md`,
`docs/reports/p0-008/DOMAIN_IMPLEMENTATION_READINESS.md`) and unrelated
unstaged Aurora/Workspace changes remain in place. No reset, stash, clean,
cherry-pick or broad staging was run. No push was performed.

## 2. Authoritative persistence configuration

Read from the running services and the live cluster, not assumed.

| Layer | Finding |
|---|---|
| PostgreSQL server | 18.6, PID 67987, data directory `/home/navidrezadoost/.local/share/logos-penpot-native/pgdata`, `listen_addresses=127.0.0.1`, port 5433 |
| Database | `penpot`, owner `penpot`, UTF8, `C.UTF-8`, size 33 MB |
| Roles | `penpot` (superuser, login, createdb, createrole, no bypassrls), `navidrezadoost` (cluster owner) |
| Authentication | `pg_hba.conf`: local and `127.0.0.1/32` trust, all other addresses `reject` |
| Extensions | `plpgsql` 1.0, `uuid-ossp` 1.1 |
| Schema | `public` only; 59 tables, 167 indexes, 81 foreign keys, 65 primary/unique constraints, 4 check constraints, 13 functions, 0 sequences (UUID keys) |
| Migration ledger | table `migrations (module, step, created_at)`; module `main`, **173** applied steps, single timestamp 2026-11-20 19:50:09 |
| File-level migrations | `file_migration` 17 927 rows over 197 files; `file_change` 295 rows |
| File payloads | `file_data` 289 rows, 247 313 bytes, all `backend='db'`; tiered file-data storage is disabled, so document blobs live in the database |
| Object storage | backend `fs`, directory `/home/navidrezadoost/.local/share/logos-penpot-native/assets`, 108 files, 243 454 bytes, two-level hex keys `id[0:2]/id[2:4]/id[4:32]` |
| Object references | 108 `storage_object` rows (all `valid`, none deleted) map 1:1 onto 108 stored files |
| Durability settings | `fsync=on`, `synchronous_commit=on`, `full_page_writes=on`, `data_checksums=on`, `wal_level=replica` |
| Point-in-time recovery | **not available**: `archive_mode=off`, `archive_command=(disabled)`, `wal_keep_size=0` |
| Disk | `/` 929 GB with 573 GB free; backup root on the same volume |

PostgreSQL alone does not hold all recoverable data. Document payloads are in
`file_data`; thumbnails, media and generated files are `storage_object` rows
resolved through the filesystem object store. Both layers were captured.

## 3. Recovery point

| Item | Value |
|---|---|
| Directory | `/home/navidrezadoost/.local/state/logos-penpot-native/backups/p0-010a-20261130T104659` (mode 700, outside Git) |
| Recovery point time | 2026-11-30 10:46:59.941579+03:30 |
| WAL position | `0/7A9C6E0` |
| Transaction snapshot | `27117:27117:` |
| Database dump | `penpot-baseline.dump`, custom format, compression 6, 1 644 599 bytes, 429 archive entries, 58 tables with data |
| Dump SHA-256 | `c2ba3c67dec741e0b1e81ef4260e890233c377839810835adfeea60302c25173` |
| Roles | `roles-no-passwords.sql`, 650 bytes, SHA-256 `b4cad1a1529f55b89d7caa81e5fd683b0aea01038418556cc71b60528a5d92a7` |
| Object storage | `objects/`, 108 files, 243 454 bytes; aggregate digest `f13288d2969c2af900b1a4c295d378fb` |
| Manifest | `MANIFEST.sha256`, 112 entries; `sha256sum -c` re-verified 112/112 OK |
| Total size | 3.0 MB |
| Protection | Directory mode 700; dump, roles, manifest and object digests mode 600 |

Method and consistency:

- The database was extracted with `pg_dump --format=custom` while connected as a
  superuser role with a read-only default transaction. `pg_dump` takes a single
  transaction snapshot, so the dump is internally consistent at the recorded
  recovery point. The live data directory was never copied, and the server was
  never restarted.
- The object store was copied with `cp -a` after a pre-copy checksum listing, and
  the post-copy listing was byte-identical (`OBJECT_STORE_STABLE=yes`); the copy
  digests match the live digests.
- The two layers cannot be captured atomically together. This is acceptable
  here because object keys are content-addressed and immutable: a file added
  after the dump would be an unreferenced extra, and a file removed after the
  dump would be reported by the reference check below. All 108 database
  references resolve in the copy, and the copy holds no unreferenced file, so
  the captured pair is consistent.
- Roles are exported without passwords. `password_encryption` is
  `scram-sha-256`, so a password dump would carry credential material beside the
  data; the isolated drill uses local trust auth instead. The file therefore
  contains role names and attributes only. No key, token or password appears in
  this report.

## 4. Isolated restore

| Item | Value |
|---|---|
| Instance root | `/home/navidrezadoost/.local/state/logos-penpot-native/p0-010a-restore` (mode 700) |
| Data directory | `<root>/pgdata` (separate cluster, created with `initdb`, PostgreSQL 18.6, `C.UTF-8`) |
| Port | 5544 (checked free before use; live 5433 untouched) |
| Restored database | `penpot_restore`, owner `penpot`, created from `template0` |
| Object-storage destination | `<root>/objects-restore` (isolated copy of the capture) |
| Role handling | `penpot` recreated with identical attributes, then `pg_restore --no-owner --role=penpot` |
| Restore command | `pg_restore --exit-on-error --no-owner --role=penpot -d postgresql://127.0.0.1:5544/penpot_restore` |
| Result | exit 0, no messages on stderr |
| Live coupling | the live backend holds no connection to 5544; only the drill's psql sessions appear in its `pg_stat_activity` |

## 5. Original versus restored comparison

`docs/reports/p0-010/p0-010a-inventory.sql` was run against both databases. The
outputs are identical line for line except two expected physical facts:

```
2c2
< identity|penpot|18.6|33 MB
---
> identity|penpot_restore|18.6|31 MB
```

Everything else matched, including:

- extensions `plpgsql` 1.0 and `uuid-ossp` 1.1;
- schema counts 59 / 167 / 81 / 65 / 4 / 13 / 0;
- migration ledger 173 steps, hash `4561d184848c7e070f49bba4aee663e4`;
- row counts for all 59 tables, including `profile` 3, `team` 4,
  `team_profile_rel` 4, `project` 144, `project_profile_rel` 144, `file` 197,
  `file_data` 289, `file_thumbnail` 211, `file_change` 295,
  `file_migration` 17 927, `storage_object` 108, `audit_log` 23 183;
- payload digests: `file_data` md5 over all rows
  `86f1ce70514549db2106ef7d25c65cfe`, total bytes 247 313, storage-object id
  digest `b07fe95d2a060579cc1afb586023bc99`;
- ownership: every public table owned by `penpot`;
- reference checks all zero: files without project, projects without team,
  membership rows without their parents, `file_data`/`file_thumbnail` without
  file, thumbnails without storage object, profile/team photo objects missing.

The 2 MB database-size difference is physical only (fresh load versus a
long-lived heap with bloat and free space). No data difference was found.

## 6. Recovery correctness tests

| Test | Method | Result |
|---|---|---|
| Domain queries | `p0-010a-domain-queries.sql` reproduces the backend's own SQL from `rpc/commands/teams.clj`, `rpc/commands/projects.clj` and `binfile/common.clj` | identical output on both databases: teams 1 (digest `01b4603e…`), projects 138 (digest `f20622ea…`), file-with-data row (807 bytes, md5 `40a06a51…`), permission rows 2 (digest `fdb71c1e…`) |
| Identifier preservation | UUID primary keys compared through the row-count and payload digests above | preserved; no rekeying observed |
| Membership and file relations | foreign-key probes and digest of `team_profile_rel`/`project_profile_rel` | intact |
| Document payload integrity | project decoder `backend/scripts/decode-file-data` on the blob exported from each database | disposable file `New File 112`: 1 page, 2 objects; baseline user file `Logos Baseline Project / New File 1`: 1 page, 4 objects; live and restored JSON byte-identical |
| Storage objects readable | every restored `storage_object.id` resolved to `id[0:2]/id[2:4]/id[4:32]` in the isolated store | 108 of 108 resolved, 0 missing |
| Storage content identity | SHA-256 per file, aggregate digest | `f13288d2969c2af900b1a4c295d378fb` identical for live store, capture and isolated destination |
| Extensions and functions | `uuid_generate_v4()`, `gen_random_uuid()` executed against the restored database | both return values; `uuid-ossp` 1.1, `plpgsql` 1.0 |
| Transaction rollback | inserted a disposable project plus membership inside a transaction, then rolled back | inside 1 project / 1 relation, after rollback 0 / 0; project count returned to 144 |
| Live independence | live counts, connections and service health re-checked after the drill | unchanged: 3 profiles, 4 teams, 144 projects, 197 files, 289 `file_data`, 108 objects; `audit_log` still 23 183 rows with latest entry 2026-11-30 10:25:29; backend and Nginx still answer 200 |

Data-level recovery is proven: the schema, all rows, payload bytes, storage
references and the backend's own read queries match the live database, and the
project's decoder reads restored documents.

Application-level recovery is **not** proven and was not attempted. Pointing a
backend at the restored database would run `ig/init-key ::migrations` on startup
and would need a second Redis/Valkey for the worker queue; sharing the live
Valkey would let a second instance consume live tasks. That drill is listed as
NOT RUN below.

## 7. First additive migration gate

Source conventions, read from the tree:

- Migrations live in `backend/src/app/migrations/sql/` named
  `NNNN-kebab-case-description.sql`, four-digit zero-padded and sequential.
  Current files run 0001-0158; **0159 is the next free number**.
  `sql/XXXX-drop-obsolete-tables.sql` is a disabled template, not a step.
- Long-running data migrations may instead be Clojure namespaces in
  `backend/src/app/migrations/clj/` (`migration_0023.clj`, `migration_0145.clj`)
  using the `app.util.migrations` runner.
- Every step is registered in order in the `migrations` vector of
  `backend/src/app/migrations.clj` as
  `{:name "NNNN-description" :fn (mg/resource "app/migrations/sql/NNNN-description.sql")}`.
- The applied step name in the ledger equals the `:name` key. The runner
  records `(module='main', step)` in `migrations`; the module is passed by
  `ig/init-key ::migrations`.
- Migrations run automatically at backend startup when the pool is not
  read-only, so any migration rehearsal must target a throwaway database.

Checklist for the first additive Organization migration:

| Gate | Requirement | Status |
|---|---|---|
| Table `logos_organization` | UUID primary key, non-empty name, nullable description, nullable logo storage reference, creator profile FK, timestamps | specified in `LOGOS_ORGANIZATION_FIRST_SLICE.md`; not created |
| Table `logos_organization_member` | organization/profile FKs, server-owned role key, unique `(organization_id, profile_id)` | specified; not created |
| Creator/owner atomicity | organization plus its owner membership in one transaction | specified; not implemented |
| Static owner role | server assigns the owner key; caller role/permission input rejected | specified; not implemented |
| Constraints and indexes | foreign keys, checks, unique index on the membership pair | specified; not created |
| UUID identity | `uuid` primary keys with `gen_random_uuid()` default, matching existing tables | convention confirmed on existing tables |
| Feature flag | server-owned, default off, enforced in backend and UI | specified; not implemented |
| Legacy compatibility | `project.team_id`, legacy grants and the permission resolver untouched | required; untouched |
| Forward migration | file `0159-*.sql` plus a registry entry in `migrations.clj` | not written |
| Reversible behaviour | disable the flag first; keep new tables and data; destructive rollback needs an approved retention plan | specified |
| Backup-based recovery | this recovery point plus a verified restore | satisfied by this report |

No migration was created or executed in this iteration.

## 8. Disposable resource registry

`docs/reports/p0-010/p0-010a-resource-registry.sql` lists projects whose names
match the recent browser-suite patterns `P0-008B-R2-*`, `P0-00NN*`,
`D1C-Drop-Target-*`, `R3-UNDO-REDO-*` and `D1D1-*`.

| Metric | Value |
|---|---|
| Matching projects | 131 (33 already soft-deleted) |
| Matching files | 191 (154 live) |
| Ownership | team `Default` (`b3e8aed6-fabf-80af-8008-faafcfb47f53`), owner `navidrezadoost07@gmail.com` |
| Examples | `P0-008B-R2-1796021453600-long-project-name-…-live`, `D1C-Drop-Target-1796021356930`, `R3-UNDO-REDO-1796021599946` |

No project or file was deleted. The registry is a candidate list, not a
deletion set: the name patterns also match older suite runs and must be
tightened before use.

Proposed opt-in cleanup mechanism for a later authorized iteration:

1. Select candidates by explicit project id list, never by a bare name pattern.
2. Verify the team owner matches a named test profile and that the project
   creation timestamp falls inside a declared test window.
3. Refuse any candidate that has a non-test owner, a share/membership with
   another profile, or a project id outside the reviewed list.
4. Dry-run first and print the exact ids and counts; require an explicit
   confirmation flag for the real run.
5. Soft-delete through the existing application deletion path (respecting
   `PENPOT_DELETION_DELAY`) instead of SQL `DELETE`, so normal retention and GC
   apply.
6. Log every removal with actor, timestamp and ids, and keep the pre-run
   inventory for rollback.

## 9. Validation summary

| Check | Status | Evidence |
|---|---|---|
| Git identity and task-owned changes | PASS | section 1 |
| Commit `5aa06edcf8` scope and message | PASS | `check-commit` exit 0 |
| Live storage configuration inventory | PASS | section 2 |
| Consistent recovery point | PASS | dump plus object capture, manifest verified |
| Backup checksums | PASS | 112/112 manifest entries OK |
| Isolated restore | PASS | exit 0; independent comparison follows |
| Original versus restored counts | PASS | identical except database name and physical size |
| Reference and payload integrity | PASS | payload digests and zero orphan checks |
| Storage object resolution | PASS | 108/108 in the isolated destination |
| Native document decode | PASS | project decoder, identical JSON |
| Transaction rollback | PASS | probe rows removed |
| Live environment intact | PASS | counts unchanged, services 200, no cross connections |
| Application-level recovery drill | NOT RUN | needs a second backend and an isolated queue; not authorized here |
| Point-in-time recovery | NOT RUN | `archive_mode=off`; no WAL archiving exists to test |
| Role password restore | NOT RUN by design | password material deliberately excluded |
| Organization migration | NOT RUN | out of scope for P0-010A |

## 10. Recovery and rollback procedure

Restore the database:

```
pg_ctl -D <new-empty-datadir> -w start
psql -h 127.0.0.1 -p <port> -U <admin> -c \
  "CREATE ROLE penpot SUPERUSER INHERIT CREATEROLE CREATEDB LOGIN NOREPLICATION NOBYPASSRLS;"
psql -h 127.0.0.1 -p <port> -U <admin> -c \
  "CREATE DATABASE penpot_restore OWNER penpot ENCODING 'UTF8' LC_COLLATE 'C.UTF-8' LC_CTYPE 'C.UTF-8' TEMPLATE template0;"
pg_restore --exit-on-error --no-owner --role=penpot \
  -d "postgresql://127.0.0.1:<port>/penpot_restore?user=<admin>" \
  <backup>/penpot-baseline.dump
```

Restore object storage: copy `<backup>/objects/` over the content of
`PENPOT_OBJECTS_STORAGE_FS_DIRECTORY`, or place it at a new path and point the
backend at it. Keys are derived from `storage_object.id`, so no index rebuild is
needed.

Verify: run `p0-010a-inventory.sql` against the restored database and diff
against the live output; only the database name and physical size may differ.
Then run `p0-010a-domain-queries.sql` for the dashboard and file-load paths.

Roll back an application change: disable the server-owned feature flag first and
redeploy. The additive tables and their rows are kept. A destructive schema
rollback needs an approved retention decision and a fresh restore, never an
automatic drop.

Full drill, reproducible: `bash docs/reports/p0-010/p0-010a-recovery-drill.sh`.

The drill's isolated cluster was stopped after verification. Its data directory
is kept at
`/home/navidrezadoost/.local/state/logos-penpot-native/p0-010a-restore/pgdata`
for review and can be restarted with
`pg_ctl -D <that path> -l <root>/startup.log -w start`. Because the drill
cluster uses local trust auth, keep it stopped unless a drill is running.

## 11. Remaining risks

- No point-in-time recovery: `archive_mode=off`. The recovery point is a logical
  dump at a single moment; anything written after it is lost. The data directory
  and the dump sit on the same disk, so a host failure loses both. An off-host
  copy is not present.
- Role passwords are not backed up. A future cluster rebuild must reset them.
- The object store and the database were captured in sequence, not atomically.
  The content-addressed keys and the reference check make this safe for this
  dataset; a store with in-place overwrites would need a different method.
- The isolated drill proves data-level recovery only. Startup migrations, worker
  queues, cache state and session handling were not exercised against a restored
  database.
- The disposable-resource registry matches 131 projects by name pattern; those
  patterns need tightening and ownership checks before any cleanup run.
- The backup has no retention policy yet. Decide how many recovery points to
  keep and where the off-host copy lives before the Organization migration.

## 12. Evidence artifacts

- Backup: `/home/navidrezadoost/.local/state/logos-penpot-native/backups/p0-010a-20261130T104659`
  (`MANIFEST.sha256`, `MANIFEST.txt`, `recovery-point.txt`, object digests).
- Restore: `/home/navidrezadoost/.local/state/logos-penpot-native/p0-010a-restore`
  (`pg_restore.log`, `initdb.log`, `startup.log`, `inventory-*.txt`,
  `inventory.diff`, `objects-restore/`).
- Comparison outputs: `/tmp/p0-010a/inventory-live.txt`,
  `/tmp/p0-010a/inventory-restored.txt`, `/tmp/p0-010a/inventory.diff`,
  `/tmp/p0-010a/domain-live.txt`, `/tmp/p0-010a/domain-restored.txt`,
  `/tmp/p0-010a/decode-live.json`, `/tmp/p0-010a/decode-restored.json`,
  `/tmp/p0-010a/decode2-live.json`, `/tmp/p0-010a/decode2-restored.json`,
  `/tmp/p0-010a/rollback-probe.out`, `/tmp/p0-010a/registry.txt`,
  `/tmp/p0-010a/manifest-check.txt`.
- Scripts: `docs/reports/p0-010/p0-010a-recovery-drill.sh`,
  `p0-010a-inventory.sql`, `p0-010a-domain-queries.sql`,
  `p0-010a-resource-registry.sql`.
