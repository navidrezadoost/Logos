# LOGOS P0-010B2B-R1 — Final Rollback Gate Repair and Qualification

**Role:** Senior Release and Infrastructure Engineer reporting to the Logos CTO
**CTO decision under review:** CHANGES REQUIRED on commit `d7bd052536`
(rollback assertion propagation, runtime isolation, credential handling,
feature-flag contract, previous-backend compatibility, recovery-key custody)
**Canonical repository:** `/home/navidrezadoost/Documents/Github/Logos`
**Branch:** `logos/ui-aurora-r1d1d2c-file-explorer`
**Reviewed commit (parent):** `d7bd052536`
**Date:** 2026-11-30

## Exit status

**LOGOS P0-010B2B-R1 BLOCKED**

Every mandatory safety, isolation, credential and rollback test in this
iteration passes, the release candidate is identifiable, and the previously
hidden assertion defect is fixed and proven to fail closed. The live rollout
stays BLOCKED because independent recovery-key custody cannot be verified on
this host: the only writable storage outside the live machine is the USB backup
device itself, which section 6 forbids as the recovery-key location. The
live-only items in section 10 (backend restart, asset deployment, live feature
activation, live browser acceptance) were not executed and remain NOT RUN.

## 1. Root cause and exact fix for the `FAILS` defect

`docs/reports/p0-010/p0-010b2b-rollback-rehearsal.sh` ran every assertion block
inside a pipeline:

```bash
{ login; rpc; [ "$s" = 200 ] && pass ... || fail ...; } | tee "$OUT/x.txt"
```

A pipeline runs each element in a subshell. `fail` incremented the shell
variable `FAILS` inside that subshell, so the parent shell kept `FAILS=0` and
the final `[ "$FAILS" = 0 ] || exit 1` never fired. A run that printed
`FAIL ...` still exited 0.

The fix removes the dependency on a subshell variable. `pass` and `fail` now
append the check name to a status file that lives in a private per-process
session directory:

```bash
pass() { printf 'PASS  %s\n' "$*"; printf '%s\n' "$*" >> "$PASSFILE"; }
fail() { printf 'FAIL  %s\n' "$*"; printf '%s\n' "$*" >> "$FAILFILE"; }
```

The exit status is derived from the status file, not from a variable, so it
survives logging and any subshell:

```bash
finish() {
  nfail="$(wc -l < "$FAILFILE" | tr -d ' ')"
  if [ "$nfail" = 0 ]; then echo "RESULT: PASS ($npass checks, 0 failures)"; exit 0; fi
  echo "RESULT: FAIL ($npass passed, $nfail failed)"; exit 1
}
```

Each mode now runs its body in the current shell through `run_logged` (output
redirected to a file, then echoed), not through a pipeline. A status file in
the private session directory also means a nested invocation can never truncate
the parent's record of failures. A failed `curl`, `jq`, `psql`, login or RPC is
recorded as a failure; an HTTP 200 alone is never treated as a valid response
(`get-teams`, `get-projects` and the flag-off bodies are parsed for content,
and the organization RPCs must carry `code=feature-disabled`).

## 2. Negative self-test evidence

`selftest` runs a controlled probe (`selftest-probe`) that injects one and then
two deliberate failures through the real check path, then verifies the four
required properties.

Evidence: `~/.local/state/logos-penpot-native/evidence/p0-010b2b-r1/final/selftest.txt`

| Property | n=1 | n=2 |
| --- | --- | --- |
| Failed assertion appears in the log | PASS | PASS |
| Test command returns nonzero | PASS (exit 1) | PASS (exit 1) |
| No overall PASS status printed | PASS | PASS |
| Database state unchanged | PASS (4 rows) | PASS (4 rows) |
| Probe prints `RESULT: FAIL` | PASS | PASS |

`RESULT: PASS (11 checks, 0 failures)` for the self-test itself. The probe log
(`final/selftest-probe-1.txt`) shows
`FAIL SELFTEST-INJECTED-FAILURE-1 (deliberate)` followed by
`RESULT: FAIL (1 passed, 1 failed)`.

## 3. Runtime and database isolation enforcement

`guard_isolation` runs before any mutation and resolves the target from the
server and the filesystem, not from the configurable defaults:

- resolves `current_database()`, must be `penpot_restore`; the live `penpot`
  name is rejected explicitly;
- resolves `current_setting('port')`, must be `5544`;
- resolves `current_setting('data_directory')`, must be under
  `~/.local/state/logos-penpot-native` and must not be inside the live runtime
  `~/.local/share/logos-penpot-native`;
- rejects a data directory that is a symlink or alias (`realpath -m` equality);
- requires the object store to exist, be a real directory, resolve under the
  isolated state root, and not be a symlink or a path inside the live runtime;
- rejects the live ports `5433`, `6060`, `6061`, `3449` in any configured
  origin or port.

Resolved target:
`db=penpot_restore port=5544
data_directory=~/.local/state/logos-penpot-native/p0-010a-restore/pgdata
objects=~/.local/state/logos-penpot-native/p0-010b1/iso/objects`.

Negative tests (`guard-selftest`, five misconfigured targets) each return
exit 2 and print no `isolation OK`, so the guard rejects them **before any
write**:

| Misconfiguration | Result |
| --- | --- |
| `PG` → live database `5433/penpot` | rejected |
| `PG` → wrong PostgreSQL port `5546` | rejected |
| `ORIGIN_ON` → live backend port `6060` | rejected |
| `OBJ_DIR` → live object-store path | rejected |
| `OBJ_DIR` → symlink to the live runtime | rejected |

## 4. Credential handling

The tracked rollback script no longer contains a password. It loads test
identities from a protected file that lives outside the repository:

- `IDENT_FILE` default `~/.local/state/logos-penpot-native/p0-010b1/iso/test-identities.env`;
- the loader rejects a missing file, a symlink, a file owned by another user,
  and any mode other than `600` or `400` (the live file is `600`, owner
  `navidrezadoost`).

Credentials never enter a child process command line. The login helper builds
the JSON body with `python3` reading the email and password from a scoped
environment prefix, then pipes it to `curl --data-binary @-`, so the password
never appears in `argv` or in a log. Session cookies and login responses are
written only to a private `mktemp -d` directory (`mode 700`); the directory is
removed by the `EXIT`/`INT`/`TERM` trap. The trap removes only that
`mktemp` directory and never touches user files or the protected auth state.
The existing live/auth state and the earlier recovery packages are untouched.

## 5. Feature-flag assertions

Flag off (`legacy-off`, `org-off`), runtime `6072`:

| Check | Result |
| --- | --- |
| Login | HTTP 200 |
| `get-profile`, `get-teams`, `get-projects` (legacy) | HTTP 200, valid JSON arrays |
| `get-logos-organizations` | HTTP 400, `code=feature-disabled` |
| `create-logos-organization` | HTTP 400, `code=feature-disabled` |
| Organization rows created while off | 0 |

Flag on (`org-on`), runtime `4477`:

| Check | Result |
| --- | --- |
| `create-logos-organization` | HTTP 200 |
| Returned id is a UUID | `5ce37073-b6d7-805e-8009-0669eba0c932` |
| Persisted name | exact match `B2B-R1-ORG-1796044442` |
| `organization-owner` membership | exactly one, `active` |
| `get-logos-organizations` | HTTP 200, list contains the id |

Flag off again (`org-off`): Create and List are both denied with
`code=feature-disabled`, and the existing organization rows are preserved
(count unchanged).

The flag-off contract is the specific `feature-disabled` code, not an
arbitrary 4xx/5xx response.

## 6. Previous-backend compatibility

The pre-0159 backend revision `08e498ba75` was exported read-only from git and
started against the 174-schema isolated database on port 6073.

| Check | Result |
| --- | --- |
| Normal startup and HTTP | PASS |
| Ledger idempotency | 174, unchanged |
| Organization migration replayed | no |
| Login (disposable identity) | HTTP 200 |
| `get-profile`, `get-teams`, `get-projects` | HTTP 200 |
| `get-file` (read a real native Design File) | HTTP 200, file id unchanged |
| Existing file count | 228 before, 228 after |
| Project/Team permissions | representative reads succeeded |

A complete Workspace smoke then ran against the rollback build. The established
`logos-native-undo-redo-acceptance.spec.js` ran headed against a frontend
served on 4478 and proxying to the old backend on 6073:

```
✓ authenticated native Workspace undo and redo of a disposable shape
  1 passed
```

The spec created a disposable project and file, added a rectangle, undo
removed it, redo restored it, the `update-file` save returned HTTP 200,
`Saved` was reached, a reload returned the rectangle, and the run recorded no
page errors and no console errors
(`final/old-smoke-evidence/r3-undo-redo/undo-redo-result.json`). This is a real
Workspace create/edit/save/reload/persist cycle on the rollback build, not a
narrower RPC proxy.

## 7. Production recovery-key readiness

The encrypted USB archive was retrieved, decrypted with the rehearsal key, and
verified in an isolated rehearsal:

| Check | Result |
| --- | --- |
| USB archive checksum recheck | OK |
| GPG decryption | OK (AES-256) |
| `--verify-package` on the decrypted package | VERIFIED |
| Manifest entries / object files | 120 / 109 |
| Migration ledger in the package | 173 |

`cleanup` in `p0-010b2a-independent-backup-verify.sh` no longer deletes the
plaintext staging. It now keeps the staging directory (`mode 700`) and prints a
retention notice. The staging directory from this run is retained at
`~/.local/state/logos-penpot-native/p0-010b2b-r1-recovery-staging/<stamp>` and
will not be removed without separate authorization.

Custody limitation: this host has exactly two writable storage locations
outside `/tmp` (tmpfs on the live host): the live disk `nvme0n1` and the USB
device `sda` (mount `/run/media/navidrezadoost/1204-1462`, UUID `1204-1462`).
Section 6 requires a protected recovery copy of the production credential
**outside the live host and outside the USB backup device**. No such location
exists here. The rehearsal passphrase is on the live host
(`~/.local/state/logos-penpot-native/p0-010b2b-keys/backup.pass`, `mode 600`),
so losing the host loses the ability to decrypt the only off-host copy. No new
key was generated. Therefore independent key custody is **not verified** and
the live rollout is BLOCKED.

Operator procedure required before unblocking: store a separate production
recovery passphrase in an operator-held secret store (password manager, sealed
paper, or a second physical device), record only its retrieval reference outside
the repository, and rehearse retrieval and decryption from that store on a
machine that is not the live host. The runner must not be the only holder of the
credential.

## 8. Source and build artifact manifest

Evidence: `~/.local/state/logos-penpot-native/evidence/p0-010b2b-r1/source-identity-r1.txt`.

| Item | Value |
| --- | --- |
| Branch | `logos/ui-aurora-r1d1d2c-file-explorer` |
| Parent commit | `d7bd05253601a98a6b9ab7bdd0619cc4c26b5801` |
| R1 commit | this scoped commit (parent `d7bd052536`) |
| Live served `js/main.js` | `431fa10e…3aa95a` (unchanged) |
| Live served `css/main.css` | `094612b4…995b4d95` (unchanged) |
| Isolated served `js/main.js` | `1ac4ee0c…ff350027` |
| Isolated served `css/main.css` | `32e5b614…8a358bc` |
| `backend/src/app/migrations.clj` | `c2018c6a…875f6d4` |
| `0159-add-logos-organization-tables.sql` | `8b332a38…1acd89` |
| `exporter/target/app.js` | `8f13e146…e4cfea2` |
| `frontend/pnpm-lock.yaml` | `a732d834…be73df` |
| `backend/deps.edn` | `802534c3…a08136e` |
| `frontend/package.json` | `02c23453…f007` |
| Root `package.json` | `b4f91c4d…ca3f4` |

Backend runtime: the backend runs from source (`clojure -M:dev -m app.main`),
there is no backend jar. The isolated flag-on backend adds
`enable-registration enable-logos-organizations disable-admin-console` and
drops worker/smtp/prepl/urepl/nrepl/auto-file-snapshot/access-tokens/webhooks.
The live backend flag set (read-only from the process environment) does **not**
contain `enable-logos-organizations` and is unchanged.

Release-candidate boundary: the R1 candidate is **test-harness and evidence
only** — `p0-010b2b-rollback-rehearsal.sh`,
`p0-010b2a-independent-backup-verify.sh` (staging retention) and this report.
The application code under qualification is the already accepted Organization
slice at `18eabba3b0` / `280858a169`. The uncommitted Aurora dashboard and
Workspace working-tree changes (about 24 files) are **excluded** from this
candidate, exactly as they were excluded from the served assets. No frontend
build asset was rebuilt or redeployed in this iteration.

## 9. Exact files changed

| File | Change |
| --- | --- |
| `docs/reports/p0-010/p0-010b2b-rollback-rehearsal.sh` | assertion propagation fix, isolation guard, credential loader, flag-off contract, previous-backend and Workspace compatibility, negative self-tests |
| `docs/reports/p0-010/p0-010b2a-independent-backup-verify.sh` | keep decrypted staging for operator retention instead of deleting it |
| `docs/reports/p0-010/P0-010B2B-R1-ROLLBACK-QUALIFICATION.md` | this report |

## 10. Test results (exact names and results)

| Test | Command | Result |
| --- | --- | --- |
| Assertion self-test | `rollback-rehearsal.sh selftest` | PASS (11/11) |
| Isolation guard | `rollback-rehearsal.sh guard` | PASS |
| Isolation negative tests | `rollback-rehearsal.sh guard-selftest` | PASS (10/10) |
| Inventory | `rollback-rehearsal.sh inventory` | PASS |
| Flag off legacy flows | `rollback-rehearsal.sh legacy-off` | PASS (11/11) |
| Flag on organization create | `rollback-rehearsal.sh org-on` | PASS (7/7) |
| Flag off again | `rollback-rehearsal.sh org-off` | PASS (7/7) |
| Deliberate deployment failure | `rollback-rehearsal.sh failure` | PASS (3/3) |
| Previous backend RPC compatibility | `rollback-rehearsal.sh old-backend` | PASS (10/10) |
| Workspace undo/redo vs rollback build | `rollback-rehearsal.sh old-smoke` | PASS (1/1 spec) |
| HTTP authorization matrix | `p0-010b1-r1-http-security-matrix.sh` | PASS (36/36) |
| Organization browser acceptance | `logos-iso-organizations-acceptance.spec.js` | PASS (1/1) |
| Native acceptance regression (headed) | 7 acceptance specs, repository config | PASS (7/7) |
| Backup integrity | `p0-010b2a-independent-backup-verify.sh --verify-package` | VERIFIED |
| Recovery-key retrieval rehearsal | USB checksum + decrypt + verify | PASS |
| `bash -n`, `shellcheck -S warning`, `git diff --check` | both scripts | PASS |
| Clojure lint/format (`clj-kondo`, `cljfmt`) | — | NOT RUN (tools absent; no Clojure changed) |

### Native regression note (headless vs headed)

The native acceptance specs pass 7/7 in the repository's canonical
configuration, which sets `headless: false`
(`frontend/playwright/logos-native.config.js`). A headless run of the same
specs fails one assertion:
`logos-native-project-cards-acceptance.spec.js:613` expects 2 grid columns at
the 1180 px viewport and observes 3.

Diagnosis, kept as retained evidence:

- the failure is a 6 px borderline (the 1186 px case expects 3 and passes; the
  1180 px case expects 2), and headless Chromium renders the container
  scrollbar as an overlay (0 px) while headed Chromium reserves the thin
  scrollbar (~10 px), which moves the grid across the breakpoint;
- the grid width is data-independent: the container is 868 px with 2 cards and
  with 129 cards, so accumulated test data does not cause it;
- the same assertion fails against the **live** build on `3449` with the live
  session, so the failure is not introduced by R1 and not caused by the
  isolated build.

The earlier passing evidence at 16:06 was a headed run
(`iso/evidence/zpc-iso-headed.log`, `1 passed`). Re-running the seven specs
headed reproduces the pass.

## 11. Git status and scoped commit

Working tree before this commit: 8 staged architecture documents, 2 modified
R1 harness scripts (unstaged), about 24 unrelated unstaged/untracked Aurora
files, none of which belong to this task. Commit discipline:

- no `git add .`, no `git reset --hard`, no `git clean`, no broad formatting;
- only the three R1 files are staged, through a temporary index seeded from
  `HEAD`, so the staged architecture documents and the Aurora files stay out of
  the commit;
- no push.

## 12. Remaining live rollout blockers and unverified checks

| Item | Status |
| --- | --- |
| Independent recovery-key custody outside host and USB | BLOCKED (no such storage on this host) |
| Live database migration 0159 | NOT RUN (not authorized) |
| Live backend restart / asset deployment / flag activation | NOT RUN (not authorized) |
| Live browser acceptance on `3449` | NOT RUN (not authorized); the dashboard card spec was read-only reproduced for diagnosis |
| Coordinated full live database + object-store restore | NOT RUN (not authorized) |
| Unauthorized-access checks on the live runtime | NOT RUN |
| Migration backup/restore on live | NOT RUN |
| Headless native regression | 1 borderline layout assertion fails (documented above); headed canonical run passes 7/7 |
| Clojure lint/format | NOT RUN (tools absent) |

No live migration, backend restart, asset deploy, feature-flag change, writer
pause or database write was performed. All writes were isolated-database writes
in `penpot_restore` on 5544, plus a disposable project/file created by the
Workspace smoke.

STOP.
