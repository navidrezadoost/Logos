# LOGOS P0-010B2B — Secure Release Preflight and Rollout Rehearsal

**Role:** Senior Infrastructure, Backend and Release Engineer reporting to the
Logos CTO
**CTO decision under test:** P0-010B2A recovery qualification approved;
release hardening, secure backup preparation and isolated deployment rehearsal
authorized only.
**Canonical repository:** `/home/navidrezadoost/Documents/Github/Logos`
**Branch:** `logos/ui-aurora-r1d1d2c-file-explorer`
**HEAD:** `72a32a82a0`
**Qualified commits:** B1 `280858a169`, R1 `18eabba3b0`, B2A `72a32a82a0`
**Date:** 2026-11-30

## Exit status

**LOGOS P0-010B2B RELEASE PREFLIGHT VERIFIED — AWAITING LIVE AUTHORIZATION**

Release hardening, encrypted recovery preparation, the database and
object-storage consistency protocol, build provenance and the isolated
rollback rehearsal all pass. No live migration, backend restart, asset deploy,
feature-flag change, writer pause or database change was performed. Live
rollout remains blocked until separate CTO authorization and explicit operator
approval.

## 1. Verification summary

| Check | Result |
| --- | --- |
| Live baseline unchanged (ledger 173, 0 Logos tables, 147/201/4) | PASS |
| Live services not restarted (start times predate B2B) | PASS |
| `:logos-organizations` absent from the live flag set | PASS |
| Staged architecture docs and unrelated Aurora files preserved | PASS |
| Existing recovery points preserved (host + USB) | PASS |
| Backup script: syntax and `shellcheck -S warning` | PASS |
| Backup script hardening: physical-device ancestry check | PASS |
| Backup script hardening: destination identity and anti-bypass | PASS |
| Backup script hardening: explicit config redaction allowlist | PASS |
| Backup script hardening: ownership-tracked cleanup and port re-check | PASS |
| Negative tests (UUID, same-disk, capacity, tamper, missing, interrupt) | PASS |
| Encrypted package (GPG AES-256) built, transferred and verified | PASS |
| Key custody separated from the backup device and the repository | PASS |
| Restore from the decrypted copy into an isolated cluster | PASS |
| Object-storage consistency protocol proven fail-closed | PASS |
| Isolated frontend build without touching active outputs | PASS |
| Isolated rollback rehearsal (flag on/off, previous build) | PASS |
| Deliberate deployment failure simulated safely | PASS |
| HTTP authorization matrix (36 checks) | PASS |
| Native browser regression (7 specs) + Organization UI acceptance | PASS |
| Post-migration logical backup/restore drill | PASS |
| `git diff --check`, `bash -n`, `./scripts/check-commit` | PASS (see §15) |
| Clojure lint and format (`clj-kondo`, `cljfmt`) | NOT RUN (tools absent) |
| Live browser acceptance / live deployment | NOT RUN (not authorized) |
| Coordinated full database + object restore (live) | NOT RUN (not authorized) |

## 2. Boundaries observed

No live migration 0159 was applied. The live backend, frontend, exporter,
PostgreSQL, Valkey and nginx were not restarted. No live asset was deployed.
The Organization flag was not enabled on the live runtime. No live writer,
worker or GC was paused. Nothing was deleted on the USB drive or in the
repository. All work ran against the isolated runtime on ports 5544, 5546,
6381, 6070, 6071, 6072 and 4477.

## 3. Source and build identity

Read-only inventory in
`~/.local/state/logos-penpot-native/evidence/p0-010b2b/source-identity.txt`.

The live frontend is served straight from the working tree
`frontend/resources/public` (nginx `root`). Those build outputs are untracked
and ignored, and they date from 2026-11-29 11:24. The uncommitted Aurora edits
date from 2026-11-30. The served assets therefore do not contain the
uncommitted Aurora work, and a matching served-file hash does not identify a
source commit.

| Artifact | SHA-256 |
| --- | --- |
| Live served `js/main.js` | `431fa10e…3aa95a` |
| Live served `css/main.css` | `094612b4…995b4d95` |
| Live `index.html` | `2b5dc48f…24ebd05` |
| B2B isolated build `js/main.js` | `e771d8a6…4773d4d` |
| B2B isolated build `css/main.css` | `e70d7c73…9c4bb3c0` |
| R1 isolated build `js/main.js` | `1ac4ee0c…ff350027` |
| Exporter bundle `exporter/target/app.js` | `8f13e146…e4cfea2` |
| `backend/src/app/migrations.clj` | `c2018c6a…875f6d4` |
| `0159-add-logos-organization-tables.sql` | `8b332a38…1acd89` |

The backend runs from source (`clojure -A:dev -M -m app.main`); there is no
backend jar artifact. The native renderer/WASM was left unchanged and was not
rebuilt. Three builds of nominally similar sources produced three different
`main.js` hashes, which confirms that the served hash is not a provenance
proof.

The deployment candidate was built inside an isolated copy
(`~/.local/state/logos-penpot-native/p0-010b2b/build/frontend`, `common`
symlinked read-only) so the active working-tree outputs were never written to:

```
clojure -M:dev:shadow-cljs release main     # 1168 files, 912 compiled, 0 warnings, 47.4s
NODE_ENV=production node -e "import('./scripts/_helpers.js').then(h=>h.compileStyles())"
```

`sha256sum -c` over the repository's `main.js` and `main.css` passed before and
after both builds.

## 4. Backup script hardening

File: `docs/reports/p0-010/p0-010b2a-independent-backup-verify.sh`.

| Change | Detail |
| --- | --- |
| Physical ancestry | Resolves each side's parent disk with `lsblk PKNAME` and rejects two partitions of one disk, not only two filesystems |
| Destination identity | Requires `DEST_EXPECT_UUID`, rejects a missing or mismatched UUID, and never accepts a directory-only destination |
| Anti-bypass | Rejects symlinks, non-mount-root targets, bind mounts/subvolumes (`FSROOT != /`) and mount/source `MAJ:MIN` mismatches |
| Config redaction | Collects only an explicit non-secret allowlist; every other environment value becomes `***masked***`. No password, token or key is written |
| Cleanup | Installs the `EXIT/INT/TERM` trap before the first cluster start, tracks ownership of only this run's cluster, stops only that cluster, and re-checks the listener port closed afterwards |
| Verification reuse | One `verify_package_dir` function runs the full workflow, `--verify-package` and the negative tests, so the checks cannot drift |
| Encryption | New `--encrypt` mode transfers only a GPG AES-256 archive and never writes plaintext to the removable device |
| Integrity inventory | `--verify-package` prints entry counts, object count, package bytes, dump digest and the migration ledger, and writes them to an evidence file |
| Test hooks | `REQUIRED_BYTES_OVERRIDE`, `TEST_FORCE_SAME_DISK` and `TEST_INTERRUPT_STEP` allow the fail-closed paths to be exercised without destructive storage work |

## 5. Independent-device validation and negative tests

Destination: `/run/media/navidrezadoost/1204-1462` → `/dev/sda1`, FAT32, UUID
`1204-1462`, disk `sda`. Live data: disk `nvme0n1`, device `66306`. The two sit
on physically separate devices. The destination is the mount root of its own
filesystem.

Evidence: `evidence/p0-010b2b/negative-tests.log`.

| Test | Expected | Observed |
| --- | --- | --- |
| Missing destination UUID | BLOCKED, exit 2 | `DEST_EXPECT_UUID is required…`, exit 2 |
| Incorrect UUID | BLOCKED, exit 2 | `does not match expected 'WRONG-UUID'`, exit 2 |
| Same physical disk | BLOCKED, exit 2 | `same physical disk as the live database (nvme0n1)`, exit 2 |
| Insufficient capacity | BLOCKED, exit 2 | `free space … < required …`, exit 2 |
| Tampered file vs manifest | FAIL, exit 1 | `manifest does not match the files`, exit 1 |
| Missing backup file | FAIL, exit 1 | `missing file: roles-no-passwords.sql`, exit 1 |
| Interrupted verification | non-zero, no PASS | exit 143, no `MANIFEST.verified.sha256` |
| Interrupted isolated run | non-zero, clean stop | exit 143, `port 5550 closed` |
| `--verify-package` on a real package | PASS, exit 0 | entries 120, objects 109, ledger 173 |

The same-disk test uses `TEST_FORCE_SAME_DISK=1` because loop and device-mapper
targets are rejected as virtual devices. The USB drive was never reformatted,
repartitioned or written destructively.

## 6. Encrypted recovery package and key custody

`age` is not installed. GPG 2.x is available, so the package uses GPG symmetric
encryption (AES-256).

```
DEST=/run/media/navidrezadoost/1204-1462 DEST_EXPECT_UUID=1204-1462 \
PACKAGE_PASSPHRASE_FILE=~/.local/state/logos-penpot-native/p0-010b2b-keys/backup.pass \
bash docs/reports/p0-010/p0-010b2a-independent-backup-verify.sh --encrypt
```

Evidence: `evidence/p0-010b2b/encrypted-rehearsal.txt` and
`encrypted-verify-enc-20261130T152058.log`.

| Item | Value |
| --- | --- |
| USB path | `/run/media/navidrezadoost/1204-1462/logos-p0-010b2b/enc-20261130T152058` |
| Archive | `logos-p0-010b2b-enc-20261130T152058.tar.gpg` (1 707 502 bytes) |
| Cipher | GPG symkey packet `cipher 9` = AES-256 |
| Archive SHA-256 | `a2b3f88b…375aff6a`, re-checked on the USB with `sha256sum -c` |
| Plaintext on USB | none; only the archive and its checksum file were written |
| FAT32 limit | archive is far below the 4 GiB single-file cap |

Key custody design:

1. The passphrase lives in a file outside the repository on a different device
   from the backup drive, with owner-only mode (0600). It is never passed on a
   command line and never logged.
2. The script refuses a passphrase file that is empty, group/world readable,
   inside the Git repository, or on the destination device.
3. The decrypted copy is written to a private staging directory (0700) and
   wiped by the exit trap. The rehearsal confirms the staging directory is gone
   after the run.
4. If the key is lost, the encrypted archive is unreadable and is treated as
   lost. Operators must keep at least two independent key copies under separate
   custody, because the archive alone cannot be recovered.

For production, the rehearsal key must be replaced by a freshly generated key
held under operator custody, off the live host. The rehearsal key in
`p0-010b2b-keys/` is disposable and must not be reused.

## 7. Database and object-storage consistency

Inspection of `backend/src/app/storage/fs.clj` and the GC tasks shows the object
store is not append-only:

| Property | Finding |
| --- | --- |
| Write path | `put-object` writes to a temp file in the same directory and moves it into place atomically (`id->path` = `xx/yy/rest`). |
| Delete path | `del-object` calls `Files/deleteIfExists`; this removes the blob. |
| GC | `app.tasks.objects-gc`, `gc-deleted`, `gc-touched`, `delete-object` mark rows, then hard-delete rows and blobs asynchronously after the deletion delay. |
| Consequence | A database snapshot can reference a blob that is later deleted or replaced. UUID-derived paths alone do not prove immutability. |

A consistency checkpoint must therefore quiesce the deletion and GC paths for
the duration of the copy, or the copy can miss payloads the snapshot
references. Writer quiescence is required for a live checkpoint; a read-only
maintenance window is the simplest safe form.

The protocol was proven in the isolated environment with
`docs/reports/p0-010/p0-010b2b-consistency-proof.sh` (evidence:
`evidence/p0-010b2b/consistency-proof.log`):

1. Hash the store, copy it, hash it again, and require all three to match.
2. Resolve every `storage_object` id to a real file in the copy.

| Mode | Result |
| --- | --- |
| Quiesced | copy matches snapshot start; 111/111 ids resolve; CONSISTENT |
| Deletion during the window | FAIL CLOSED, exit 1, checkpoint refused |
| Write during the window | FAIL CLOSED, exit 1, checkpoint refused |

The drift tests run against a throwaway copy of the isolated store, so the
rehearsal evidence is never damaged. No live writer or worker was paused in
B2B; the live checkpoint stays a separately authorized rollout step.

## 8. Restore from the encrypted copy

The encrypted archive was decrypted into private staging, verified against its
manifest, restored into an isolated PostgreSQL cluster (port 5550) and an
isolated object directory, and compared with the live source. Evidence:
`evidence/p0-010b2b/encrypted-verify-enc-20261130T152058.log` and
`last-verify-enc-20261130T152058.txt`.

| Check | Live | Restored |
| --- | --- | --- |
| Migration ledger | 173 | 173 |
| Object ids resolved | 109 | 109 |
| Directly referenced objects resolved | 24 | 24 |
| `file_data` payload digest | `eebfaae1…9bd18a` | equal |
| Inventory diff (schema, rows, relationships) | reference | no difference |

The isolated cluster was stopped after the run and port 5550 was confirmed
closed. The decrypted staging directory was wiped.

## 9. Isolated rollback rehearsal

Script: `docs/reports/p0-010/p0-010b2b-rollback-rehearsal.sh`. Evidence:
`evidence/p0-010b2b/rollback/`. The isolated database already had migration
0159 applied (ledger 174, `logos_organization` and
`logos_organization_member`). No live service was used.

| Step | Result |
| --- | --- |
| Inventory before | ledger 174, 2 Logos tables, 13 orgs, 4 teams, 161 projects, 220 files |
| New build, flag OFF: login, profile, teams, projects | PASS (HTTP 200) |
| New build, flag OFF: Organization RPC | PASS (denied, `feature-disabled`) |
| New build, flag ON: create disposable organization | PASS (HTTP 200, id returned) |
| Persistence in the database | PASS (row and 1 membership row) |
| Flag back OFF: legacy flows | PASS (HTTP 200) |
| Flag back OFF: Organization RPC denied again | PASS |
| Previous backend artifact (`08e498ba75`) against the 174 DB | PASS (starts, ledger stays 174, legacy RPCs 200) |
| Deliberate deployment failure (bad DB URI) | PASS (exit 255, no listener, database unchanged) |
| Inventory after | ledger 174, orgs 13, teams 4, projects 161, files 220 |

Disposable additions live only in the isolated database: one B2B rollback
organization and the organizations created by the HTTP matrix. No live project
file, team or organization was added or deleted, so the live counts stay 147
projects and 201 files. Nothing was deleted automatically.

The previous backend proves that application rollback works without a database
rollback: the old migration runner ignores the extra 0159 ledger row and
serves legacy flows against the additive schema. A coordinated full database
and object restore is only required if storage was already written by the new
schema in a way the old code cannot tolerate, or if the additive tables must be
removed.

## 10. Security findings

1. Audit-log cleanup needed: the earlier helper `set-test-passwords.sql` and the
   ISO test configs live outside the repository, so no secret is committed. The
   new backup script never writes secrets into a package or a report.
2. Redaction is fail-closed: only allowlisted configuration is written. Unknown
   variables become `***masked***`.
3. The passphrase is never a command-line argument and is never logged. GPG
   reads it from a file through `--passphrase-file`.
4. The plaintext package never reaches the removable device in `--encrypt`
   mode; only the checksummed archive is written.
5. The FAT32 destination cannot enforce owner-only permissions. This is a
   custody limitation of the current drive, not a script defect, and the
   encrypted archive removes the plaintext exposure.
6. `--verify-package` detects corruption and inconsistent tampering. It cannot
   detect a rewrite that edits a file and its manifest together. Key custody,
   the archive checksum recorded on the destination, and a second archive copy
   address that threat.

## 11. Remaining risks and gaps

| Item | Status | Note |
| --- | --- | --- |
| Clojure lint and format | NOT RUN | `clj-kondo` and `cljfmt` are not installed; the isolated ClojureScript build compiled with 0 warnings |
| Live browser acceptance | NOT RUN | Live deployment is not authorized; the deployment candidate passed the isolated regression |
| Live checkpoint (writer pause) | NOT RUN | Must be a separate authorized rollout action, per the consistency protocol |
| Coordinated full DB + object restore | NOT RUN | Only application rollback was rehearsed; the full restore path needs its own approved window |
| FAT32 destination permissions | LIMITATION | Encrypted archive mitigates exposure; an owner-only filesystem is preferable |
| Key custody rehearsal | LIMITATION | The rehearsal key sits on the live host; production must use a fresh key off the live host |
| Old backend with 0159 data | QUALIFIED | Old code ignores the extra ledger row; it must not be expected to read the Organization tables |

## 12. Live rollout runbook (documentation only)

**Gate A — Pre-deployment**

1. Obtain explicit CTO authorization and an operator-approved maintenance
   window.
2. Confirm the verified physical destination and its UUID.
3. Confirm the encrypted package and a usable recovery key under separate
   custody.
4. Record the exact source and build identity: HEAD, dirty-file hashes, served
   asset hashes.
5. Retain the current application artifacts (frontend outputs, backend source
   revision, exporter bundle, flag configuration).
6. Confirm the rollback procedure from §9.

**Gate B — Consistent recovery point**

1. Quiesce writers and pause GC, or hold a read-only maintenance window.
2. Build a fresh database and object package.
3. Transfer the encrypted archive to the independent device and verify its
   SHA-256 there.
4. Verify the manifest.
5. Run an isolated recovery rehearsal and confirm the ledger, payloads and
   object references.

**Gate C — Controlled migration**

1. Confirm exactly one pending migration, 0159.
2. Apply it under the approved strategy.
3. Verify the ledger moves 173 → 174.
4. Verify the Organization schema and constraints.
5. Verify legacy records and ids are unchanged.

**Gate D — Deployment**

1. Start the qualified backend with the flag OFF.
2. Validate health and legacy RPCs.
3. Deploy the qualified frontend assets.
4. Verify asset hashes, routes and the browser console.
5. Enable the flag only after the earlier gates pass.

**Gate E — Browser and security acceptance**

1. Run Organization creation and persistence tests.
2. Run two-user isolation tests.
3. Run unauthorized HTTP checks.
4. Run the seven native regression specs.
5. Verify Workspace save, reload, Undo/Redo and PNG export.
6. Compare data inventories before and after.
7. Inspect backend, exporter and browser errors.

**Gate F — Rollback**

1. Define objective rollback triggers.
2. Preserve all diagnostic evidence.
3. Disable the feature if needed.
4. Restore the qualified application artifacts if needed.
5. Never drop the additive tables automatically.
6. Run a full database and object restore only under its separately reviewed
   recovery procedure.

## 13. Quality checks executed

Evidence: `evidence/p0-010b2b/quality-checks.log` and the per-check logs.

| Check | Command | Result |
| --- | --- | --- |
| Shell syntax | `bash -n` ×3 scripts | PASS |
| Shell static analysis | `shellcheck -S warning` ×3 scripts | PASS |
| Backup negative tests | N1–N7 (§5) | PASS |
| Encryption/decryption | GPG AES-256 round-trip and USB checksum | PASS |
| Isolated recovery rehearsal | `--encrypt` full workflow | PASS |
| Consistency protocol | `p0-010b2b-consistency-proof.sh` ×3 modes | PASS |
| Migration startup | previous backend against ledger 174 | PASS |
| Isolated application rollback | `p0-010b2b-rollback-rehearsal.sh` | PASS |
| HTTP authorization matrix | `p0-010b1-r1-http-security-matrix.sh` | 36 PASS / 0 FAIL |
| Browser smoke (isolated candidate) | 7 native specs | 7 passed |
| Organization UI acceptance | `iso-org.config.js` | 1 passed |
| Post-migration restore drill | `p0-010b1-r1-post-migration-restore-drill.sh` | PASS |
| Git whitespace | `git diff --check` | PASS |
| Commit validation | `./scripts/check-commit` | PASS (§15) |
| Clojure lint/format | not available | NOT RUN |

The Organization UI spec asserts an empty list, so the isolated database was
reset of the R1 organizations before the run. This touches only the isolated
database; the R1 evidence files were copied to
`evidence/p0-010b2b/r1-organizations-preserved/` first.

## 14. Changed files

Task-owned (in this change):

| File | State |
| --- | --- |
| `docs/reports/p0-010/p0-010b2a-independent-backup-verify.sh` | modified (hardening, encryption, hooks) |
| `docs/reports/p0-010/p0-010b2b-consistency-proof.sh` | added |
| `docs/reports/p0-010/p0-010b2b-rollback-rehearsal.sh` | added |
| `docs/reports/p0-010/P0-010B2B-SECURE-ROLLOUT-PREFLIGHT.md` | added |

Preserved without modification: the eight staged architecture documents, the
twelve unrelated unstaged Aurora files, the untracked Aurora design and source
files, the host recovery point and the three USB recovery points. See
`evidence/p0-010b2b/git-status-b2b.txt`.

## 15. Git commit information

Branch `logos/ui-aurora-r1d1d2c-file-explorer`, parent `72a32a82a0`. Only the
four task-owned files above were staged, through a temporary index so the
persistent index and its staged architecture documents were untouched. Commit
subject and body lines stay within 80 characters and the message passes
`./scripts/check-commit`. Nothing was pushed.

## 16. CTO go/no-go recommendation

Recommendation: **GO for the live rollout gates, subject to explicit operator
approval.** Security hardening, encrypted recovery, the consistency protocol,
build provenance and the isolated rollback rehearsal all pass. The remaining
unverified items are the live-only steps (writer pause, live checkpoint, live
browser acceptance, coordinated full restore) and the absent Clojure lint
tools, which are classified in §11 and do not block preflight.

No live migration, restart, deploy or flag change was performed. Do not proceed
to live deployment without separate CTO authorization and explicit operator
approval.
