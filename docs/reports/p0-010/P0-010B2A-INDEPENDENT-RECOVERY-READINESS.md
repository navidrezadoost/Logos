# LOGOS P0-010B2A — Independent Recovery Readiness

**Role:** Senior Infrastructure and Release Engineer reporting to Logos CTO
**CTO decision under test:** P0-010B1-R1 technically accepted; live rollout not
authorized.
**Authorization:** backup readiness and non-destructive recovery verification.
**Canonical repository:** `/home/navidrezadoost/Documents/Github/Logos`
**Qualified commits:** B1 `280858a169`, R1 `18eabba3b0`
**Date:** 2026-11-30

## Exit status

**P0-010B2A RECOVERY READY — AWAITING CTO ROLLOUT AUTHORIZATION**

A fresh recovery package was built from the live runtime, copied to a verified
independent physical device, verified by fresh SHA-256 hashes read back from
that device, and rehearsed by restoring into an isolated PostgreSQL cluster and
an isolated object-storage directory. No live service, database, asset or
migration was modified, and the feature flag stays off.

## 1. Verification summary

| Check | Result |
| --- | --- |
| Live baseline (ledger 173, no Logos tables, 147/201/4) | PASS |
| Runtime config resolution (DB + object store) | PASS |
| Existing recovery point preserved | PASS |
| Migration registry includes 0159 | PASS |
| Restart would apply pending migrations | PASS |
| Independent destination discovery and validation | PASS |
| Destination independence (physical device, not directory) | PASS |
| Fail-closed negative tests (same-device, tmpfs, wrong UUID) | PASS |
| Fresh recovery package built | PASS |
| Independent copy verified with fresh SHA-256 read-back | PASS |
| Existing recovery point copied independently and verified | PASS |
| Restore rehearsal into isolated PostgreSQL + object store | PASS |
| Simulated-mode workflow (labelled, never PASS) | PASS |
| Safe deployment runbook written (not executed) | PASS |
| Live migration / deployment | NOT RUN (not authorized) |
| Restrictive permissions / encryption on the destination | BLOCKED (FAT32) |

## 2. Verified live baseline

Read-only checks against the live runtime before any work. Evidence:
`~/.local/state/logos-penpot-native/evidence/p0-010b2a/package-evidence.txt`.

| Item | Expected | Observed |
| --- | --- | --- |
| Migration ledger | 173 | 173 |
| `logos_organization` tables | absent | 0 |
| Projects | 147 | 147 |
| Files | 201 | 201 |
| Teams | 4 | 4 |
| `:logos-organizations` flag | off | absent from `PENPOT_FLAGS` |
| Services 3449 / 6060 / 6061 / 5433 / 6380 | running | open |

The baseline matches the task exactly. The live database and object store were
read only (`SELECT`, `pg_dump`, `show data_directory`).

## 3. Preflight

Evidence: `evidence/p0-010b2a/preflight.txt`.

- **Runtime config resolution (PASS).** `p0-010a-recovery-drill.sh
  --print-config` resolves the object store to
  `/home/navidrezadoost/.local/share/logos-penpot-native/assets` from verified
  configuration (running backend `PENPOT_OBJECTS_STORAGE_FS_DIRECTORY`, falling
  back to the Nginx `/internal/assets` alias), and the live database directory
  `/home/navidrezadoost/.local/share/logos-penpot-native/pgdata` from
  `show data_directory`. No path is guessed.
- **Existing recovery point preserved (PASS).**
  `backups/p0-010a-20261130T104659` is unchanged (owner-only, same timestamps);
  nothing under `backups/` was touched, deleted or overwritten.
- **Migration registry includes 0159 (PASS).**
  `backend/src/app/migrations.clj:537` registers
  `0159-add-logos-organization-tables`.
- **Restart applies pending migrations (PASS).** `apply-migrations!` runs from
  the `:app.migrations/migrations` integrant component
  (`backend/src/app/migrations.clj:540,553`;
  `backend/src/app/main.clj:279`), so a writable-pool backend startup applies
  the pending 0159 and moves the ledger from 173 to 174.
- **No live modification during preflight (PASS).** Only read-only queries and
  `--print-config` ran.

## 4. Independent destination

Evidence: `evidence/p0-010b2a/destination-discovery.txt`.

Discovered candidates and the decision:

| Candidate | Kind | Decision |
| --- | --- | --- |
| `/dev/sda1` → `/run/media/navidrezadoost/1204-1462` | external USB disk | ACCEPTED independent device |
| `/media/external` | empty directory on the root device | REJECTED (same device) |
| `/mnt`, `/run/media` (mount roots) | empty directories | REJECTED (same device) |
| `/tmp` | tmpfs | REJECTED (not a physical device) |
| snap `loop*` mounts | read-only squashfs | REJECTED (virtual/read-only) |

Accepted destination, validated on 2026-11-30:

| Property | Value |
| --- | --- |
| Device | `/dev/sda1` on USB enclosure `Silicon-Power PHD 3.0` (USB, `ID_BUS=ata`) |
| Drive | `ST2000LM007-1R8174`, serial `WDZPF0K1`, 1.8 TB |
| Filesystem | `vfat` (FAT32), UUID `1204-1462` |
| Mount | `/run/media/navidrezadoost/1204-1462`, options `rw,nosuid,nodev,...` |
| Capacity | 1.9 TB total, 1.6 TB available |
| Write permission | verified with a probe file, then removed |
| Physical independence | live DB/object device id `66306` vs destination `2049` (separate disk) |

The destination is a physical device distinct from the live database and object
storage. It also contains unrelated user data; the recovery packages were
written only into a new `logos-p0-010b2a/` subdirectory and nothing else on the
device was read, changed or removed.

**FAT32 limitation (BLOCKED for permission/encryption hardening).** FAT32 cannot
enforce owner-only file permissions and provides no encryption at rest, so the
earlier "restrictive file permissions" goal cannot be met on this filesystem.
The package contains design-file data but no credentials. This is recorded as a
residual hardening item, not a destination-acceptance failure, because the
mission's removable-storage criteria are device, filesystem, capacity, write
permission and identity. Recommendation for the next cycle: an encrypted
container (LUKS or a veracrypt/age archive) or an ext4 destination.

## 5. Recovery package design

Script: `docs/reports/p0-010/p0-010b2a-independent-backup-verify.sh`.
A complete package is written under `<dest>/logos-p0-010b2a/<timestamp>/`:

| Artifact | Purpose |
| --- | --- |
| `penpot-baseline.dump` | `pg_dump -Fc` logical backup of the live database |
| `roles-no-passwords.sql` | `pg_dumpall --roles-only --no-role-passwords` (no secrets) |
| `objects/` | copy of the filesystem object store (109 files) |
| `objects-live-before.sha256`, `objects-copy.sha256`, `objects-live-after.sha256` | object copy integrity and drift check |
| `recovery-point.txt` | wall clock, WAL LSN, transaction snapshot, DB size |
| `migration-ledger.txt` | ledger count, window, MD5 of module/step |
| `storage-object-ids.txt` | ids the restored DB must resolve in the object store |
| `inventory-live.txt` | full read-only inventory (schema, ledger, row counts, payload digests) |
| `config-inventory.txt` | runtime config with secret values masked |
| `PACKAGE.txt` | package id, capture time, origin, sizes |
| `MANIFEST.sha256` | checksums of every package file (120 entries) |

**Secrets handling.** `roles-no-passwords.sql` carries no role passwords, and
`config-inventory.txt` masks every value whose name matches
`SECRET|PASSWORD|TOKEN|KEY|URI|URL|DSN|CREDENTIAL|SMTP|MAIL|REDIS|AUTH`; only
clearly non-secret values (`PENPOT_FLAGS`, ports, storage backend, username,
sizes) are shown. No credential is written to Git or to this report.

**Database / object-storage consistency.** A single `pg_dump` is one
transactionally consistent database snapshot. The object store is
content-addressed and append-only, so the protocol is: hash the object store
before the copy, copy it, hash it again, require the before/after hash sets to
be identical, then require every `storage_object` id in the dump to resolve to
a copied file. If the before/after hashes differ, the script fails closed and
asks for a quiesced window. This does not claim an atomic DB+object snapshot;
the actual pre-deployment backup will be taken after an agreed checkpoint
(section 8).

## 6. Reproducible verification

Workflow steps enforced by the script:

1. Reject a destination that is not a physical, non-virtual, non-tmpfs mount.
2. Reject a destination on the same device as the live DB or object store.
3. Require the destination filesystem UUID to match the expected identity.
4. Verify capacity (`free >= 2x DB + 2x objects + 256 MiB`) before copying.
5. Never overwrite or delete an existing package directory.
6. Copy the package and verify it with fresh SHA-256 hashes read back from the
   destination, and require the destination file set to match.
7. Read the package back from the destination.
8. Restore into an isolated PostgreSQL cluster and an isolated object directory.
9. Compare inventory, migration ledger and object-id coverage.
10. Record evidence without secrets.

**Fail-closed negative tests (all PASS).** Evidence:
`evidence/p0-010b2a/negative-tests.log`.

| Test | Result |
| --- | --- |
| Destination on the same device as the live DB | `BLOCKED`, exit 2 |
| Destination on tmpfs | `BLOCKED`, exit 2 |
| Wrong expected filesystem UUID | `BLOCKED`, exit 2 |
| `--simulate` (same-device) run | labelled `SIMULATED`, exit 20, never PASS |

**Integrity verification (PASS).** Evidence:
`evidence/p0-010b2a/destination-verify.txt`.

- Final package: `<dest>/logos-p0-010b2a/20261130T150002` (22 MB on FAT32).
- 120 / 120 manifest entries verified with fresh hashes read from the USB copy.
- Object store unchanged across the copy window (`objects-live-before` ==
  `objects-live-after`).
- Existing P0-010A recovery point also copied to
  `<dest>/logos-p0-010b2a/existing-recovery-point-20261130T104659`;
  112 / 112 manifest entries verified from the USB copy
  (`evidence/p0-010b2a/existing-recovery-point-copy.txt`).

**Restore rehearsal (PASS).** Evidence: `evidence/p0-010b2a/independent-run.log`.

| Step | Result |
| --- | --- |
| Source of the rehearsal | the read-back copy from the independent device |
| Isolated cluster | fresh `initdb` on port 5550, own data directory |
| Object store | restored into an isolated directory |
| Migration ledger | live 173 = restored 173 |
| Inventory diff (normalised for database name/size) | empty |
| Object-id coverage | 109 / 109 `storage_object` ids resolved |

The rehearsal cluster was stopped after the comparison; the package on the
device was not modified, and no live recovery point was touched. The workflow
was also exercised in `--simulate` mode earlier
(`evidence/p0-010b2a/simulated-run.log`, exit 20) to confirm the same-device
path is labelled and is never reported as an independent-backup PASS.

## 7. Safe deployment runbook (written only — NOT executed)

No step below runs as part of P0-010B2A.

### Pre-deployment

1. Record explicit operator authorization for the rollout.
2. Agree a consistency checkpoint. Quiesce writers (pause the backend and
   workers) or accept a documented non-atomic window; stopping live writers
   needs separate authorization and is not done by this runbook automatically.
3. Take a fresh recovery package with
   `p0-010b2a-independent-backup-verify.sh` against the independent device, and
   confirm the copy verification and restore rehearsal pass.
4. Verify the git/build identity: B1 `280858a169` and R1 `18eabba3b0` are
   present, and the assets to deploy match the qualified build
   (`/js/main.js` `sha256=1ac4ee0cd2e478da820f3e6cd770d5f93b2db85a0b55126eb3bb3f2aff350027`).
5. Confirm rollback readiness: the current live assets are kept, the exporter
   browser path is set, and the rollback is "previous assets + flag off".

### Controlled migration

6. Pre-migration: verify the live ledger is 173, no `logos_organization` tables
   exist, and 0159 is the only pending step.
7. Apply 0159 with one explicit strategy (backend startup, or a controlled
   invocation). Expect 173 → 174.
8. Post-migration: confirm the ledger is 174 and exactly one new entry
   (`0159-add-logos-organization-tables`) was added. Confirm existing
   projects/files/teams are unchanged.

### Application activation

9. Deploy the qualified assets and backend with `:logos-organizations` still
   off; verify health and existing RPC behaviour.
10. Enable `:logos-organizations` only after the migration and health checks
    pass.
11. Run the authenticated Organization smoke suite against the live runtime.
12. Run the native Dashboard/Workspace regression suite (7 specs).

### Failure handling

13. Turn `:logos-organizations` off where possible; this leaves the additive
    0159 tables in place.
14. Preserve diagnostic evidence (logs, HTTP traces, error reports).
15. Do not automatically drop migration-created tables.
16. A coordinated full restore is required only when data is corrupted or the
    migration breaks existing non-Logos behaviour: quiesce writers, restore the
    verified package into the live cluster, restore the object store, then
    re-run health checks.
17. Never assume reverting a commit reverses a database migration.

## 8. Remaining blockers and residual risks

| Item | Classification | Note |
| --- | --- | --- |
| Owner-only permissions / encryption on the backup device | BLOCKED | FAT32 cannot enforce them; use LUKS/age or an ext4 destination |
| Atomic DB+object snapshot for the pre-deployment backup | NOT RUN | requires an agreed (possibly authorized) quiesced window |
| Off-host (network) copy | NOT RUN | optional; a single removable device satisfies independence but is not off-host |
| Live migration 0159 and live deploy | NOT RUN | not authorized |
| Live `:logos-organizations` flag | OFF | confirmed absent from `PENPOT_FLAGS` |

## 9. Exact files changed

| File | Change |
| --- | --- |
| `docs/reports/p0-010/p0-010b2a-independent-backup-verify.sh` | new fail-closed package builder + independent verification workflow |
| `docs/reports/p0-010/P0-010B2A-INDEPENDENT-RECOVERY-READINESS.md` | this report |

No application source, migration, asset, permission-resolver, file-payload or
unrelated Aurora file was changed. Recovery artifacts live outside Git.

## 10. Git status

- The pre-existing staged architecture documents and the unrelated unstaged
  Aurora/Workspace changes are preserved and not part of this task's commit.
- This task commits only the two files above, with the repository commit rules
  and `./scripts/check-commit` (exit 0). Nothing is pushed.

## 11. Recommendation for the next CTO go/no-go

Recovery readiness is satisfied: a fresh, verified, independent recovery
package plus an existing-recovery-point copy now exist off the live device, and
a restore rehearsal from that copy passed. Recommend **GO for the P0-010B2
rollout planning**, conditional on:

1. an explicit rollout authorization and maintenance window,
2. a fresh pre-deployment package taken at the agreed consistency checkpoint,
3. a decision on destination hardening (encrypted container or ext4), and
4. an accepted rollback check ("previous assets + flag off") before enabling
   `:logos-organizations`.
