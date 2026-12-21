# LOGOS R30 — P0011B Disposable CI Validation

**Issue:** #150
**Branch:** `development`
**Scope:** Disposable Organization Project authorization coverage
**Status:** PARTIAL — positive validation passed in the temporary Docker network; hosted CI remains outstanding

## Decision implemented

R29 Strategy A+C is implemented in the test layout:

- Automated P0011B coverage creates Organization, Team, Profile, Project, File,
  membership and Project-grant rows in a run-owned disposable database.
- The historical restore-dependent source remains available as an operator-run
  rehearsal under `backend-rehearsals` and is no longer auto-discovered by the
  default `.*-test$` Kaocha pattern.
- A dedicated Backend CI job uses PostgreSQL 18 and Valkey 9 with an explicit
  opt-in and an isolated Valkey logical database.

## Changed files

- `.github/workflows/tests-backend.yml`
- `backend/test/backend_tests/rpc_organization_project_isolated_rehearsal.clj`
- `backend/test/backend_tests/rpc_organization_project_p0011b_disposable_test.clj`
- `docs/reports/LOGOS_R30_P0011B_DISPOSABLE_CI_VALIDATION.md`

The old `rpc_organization_project_isolated_test.clj` path was renamed to the
rehearsal path. No production authorization code was changed.

## Disposable test coverage

`rpc_organization_project_p0011b_disposable_test.clj` contains two tests:

1. `p0011b-creation-governance-and-discovery`
   - feature-disabled creation;
   - organization-owner creation path;
   - organization and Team ownership checks;
   - owner read/edit access;
   - project discovery through Team and global project queries;
   - editor and outsider denial;
   - standalone Project compatibility;
   - absence of an unintended editor Project grant.

2. `p0011b-grants-scope-lifecycle-and-negative-access`
   - outsider denial across Project, File, comments, unread comments and search;
   - explicit Project viewer grant and revocation;
   - Team-only access does not grant Organization Project access;
   - explicit editor grant and File discovery;
   - deleted-file visibility;
   - disabled and archived Organization denial;
   - duplicate and move denial.

The legacy restore source contained 62 static assertions. The replacement uses
fresh fixtures for the same authorization and scope requirements and avoids the
historical `penpot_restore` database and personal filesystem path.

## Safety controls

The disposable target validator runs before `th/init-config`, `th/init-system`
and the per-test reset fixture. It requires:

- `PENPOT_P0011B_ENABLE=1`;
- `PENPOT_TEST_DATABASE_DISPOSABLE=true`;
- `PENPOT_QA_ALLOW_DESTRUCTIVE_RESET=true`;
- exact PostgreSQL URI `postgresql://postgres:5432/penpot_p0011b_qa1`;
- exact Valkey URI `redis://redis/14`;
- no loopback database target;
- current database identity `penpot_p0011b_qa1`;
- PostgreSQL server version 18 or newer.
- a live Valkey socket, `SELECT 14`, and `PING` response before fixtures run.

The dedicated job supplies a separate PostgreSQL service, separate credentials,
and Valkey logical database 14. The shared PostgreSQL 17 job skips this namespace;
P014A remains in its existing PostgreSQL 18 job. The old restore rehearsal is not
silently treated as automated coverage.

## 62-assertion reconciliation

The original restore suite had 62 static assertions. The table records the
original source line, the requirement, the replacement assertion or evidence,
and the classification. New assertion lines refer to the disposable test file.

| # | Original line | Requirement | Replacement / evidence | Classification |
|---:|---:|---|---|---|
| 1 | 37 | Restore URI is explicitly selected | Exact P0011B URI and opt-in guard at lines 43-57 | Equivalent safety boundary |
| 2 | 66 | Restore PostgreSQL port is 5544 | P0011B requires service port 5432 and verifies connection | Historical restore-only |
| 3 | 67 | Restore database is `penpot_restore` | P0011B verifies `penpot_p0011b_qa1` | Historical restore-only |
| 4 | 68 | Restore data directory is personal restore path | No personal path is accepted | Historical restore-only |
| 5 | 70 | Restore has an eligible Organization owner | `fresh-state!` creates owner, Organization and Team | Equivalent fixture setup |
| 6 | 74 | Feature-disabled creation fails | Disposable line 172 | Equivalent |
| 7 | 90 | Non-owner creation fails | Disposable line 173 | Equivalent |
| 8 | 91 | Denied creation leaves no Project row | Disposable line 195 | Equivalent |
| 9 | 103 | Created Project keeps Organization scope | Disposable line 177 | Equivalent |
| 10 | 104 | Created Project keeps Team scope | Disposable line 178 | Equivalent |
| 11 | 105 | Owner Project grant is created | Disposable line 195 plus owner permissions | Equivalent |
| 12 | 110 | Owner can read scoped Project | Disposable line 179 | Equivalent |
| 13 | 111 | Owner can edit scoped Project | Disposable line 180 | Equivalent |
| 14 | 112 | Owner discovers Project in Team listing | Disposable line 181 | Equivalent |
| 15 | 114 | Owner discovers Project globally | Disposable line 183 | Equivalent |
| 16 | 121 | Second test selects restore URI | Exact P0011B target guard | Historical restore-only |
| 17 | 128 | Second restore port is 5544 | Dedicated service uses 5432 | Historical restore-only |
| 18 | 129 | Second restore database is `penpot_restore` | Dedicated database is `penpot_p0011b_qa1` | Historical restore-only |
| 19 | 130 | Second restore data directory is personal | No personal path is used | Historical restore-only |
| 20 | 159 | Historical candidate Project exists | `fresh-state!` creates Project and File | Equivalent fixture setup |
| 21 | 160 | Historical external Profile exists | `fresh-state!` creates outsider Profile | Equivalent fixture setup |
| 22 | 166 | Project events are Organization-scoped | Disposable line 282 | Equivalent |
| 23 | 169 | File events are Organization-scoped | Disposable line 284 | Equivalent |
| 24 | 172 | Organization events are Organization-scoped | Disposable line 286 | Equivalent |
| 25 | 199 | Duplicate scoped Project denied | Disposable line 313 | Equivalent |
| 26 | 200 | Duplicate Team denied | Disposable line 314 | Equivalent |
| 27 | 201 | Move scoped Project denied | Disposable line 315 | Equivalent |
| 28 | 202 | Failed Team duplication does not change count | Disposable line 316 | Equivalent |
| 29 | 205 | Native cloning cannot inherit Organization scope | Disposable line 318 | Equivalent |
| 30 | 214 | Removing owner grant removes Project read | Disposable line 328 | Equivalent |
| 31 | 216 | Team asset permission remains denied | Disposable line 329 | Equivalent |
| 32 | 223 | Comments are hidden without Project grant | Disposable line 331 | Equivalent |
| 33 | 225 | Unread comments are hidden | Disposable line 333 | Equivalent |
| 34 | 227 | Project read check fails closed | Disposable line 335 | Equivalent |
| 35 | 232 | File edit check fails closed | Disposable line 337 | Equivalent |
| 36 | 253 | Asset by-id is denied without grant | Disposable line 353 | Equivalent |
| 37 | 256 | Asset by-id is allowed with explicit grant | Disposable line 355 | Equivalent authorization; status may be 200/307 |
| 38 | 261 | Asset by-id is denied after revocation | Disposable line 359 | Equivalent |
| 39 | 263 | Project listing hides ungranted scope | Disposable line 360 | Equivalent |
| 40 | 265 | Recent file listing hides ungranted scope | Disposable line 362 | Equivalent |
| 41 | 267 | Search hides ungranted scope | Disposable line 364 | Equivalent |
| 42 | 274 | Native Project has no Organization ID | Disposable line 374 | Equivalent |
| 43 | 275 | Native Project remains readable | Disposable line 375 | Equivalent |
| 44 | 278 | Direct grant works without membership | Disposable line 378 | Equivalent |
| 45 | 280 | Direct-granted Project is discoverable | Disposable line 379 | Equivalent |
| 46 | 288 | Team-only membership cannot read scoped Project | Disposable line 387 | Equivalent |
| 47 | 290 | Team-only membership cannot discover Project | Disposable line 388 | Equivalent |
| 48 | 292 | Team-only listing keeps native Project count | Disposable line 390 | Equivalent |
| 49 | 298 | Editor Project grant permits read | Disposable line 396 | Equivalent |
| 50 | 299 | Editor Project grant permits edit | Disposable line 397 | Equivalent |
| 51 | 300 | Editor discovers Project in Team listing | Disposable line 398 | Equivalent |
| 52 | 302 | Editor discovers Project globally | Disposable line 400 | Equivalent |
| 53 | 304 | Editor discovers recent File | Disposable line 402 | Equivalent |
| 54 | 306 | Editor can search File | Disposable line 404 | Equivalent |
| 55 | 308 | Editor Team stats remain available | Disposable line 406 | Equivalent |
| 56 | 312 | Editor sees deleted File | Disposable line 409 | Equivalent |
| 57 | 314 | Owner without grant cannot see deleted File | Disposable line 411 | Equivalent |
| 58 | 321 | Disabled Organization hides File | Disposable line 416 | Equivalent |
| 59 | 322 | Disabled Organization hides Project | Disposable line 417 | Equivalent |
| 60 | 324 | Disabled Organization hides search results | Disposable line 419 | Equivalent |
| 61 | 329 | Archived Organization denies Project | Disposable line 423 | Equivalent |
| 62 | 336 | Revoking final grant denies Project | Disposable line 429 | Equivalent |

All 62 historical requirements now have an automated disposable equivalent or
are explicitly classified as restore-only identity checks. Restore-specific
port, database-name and personal data-directory assertions are intentionally
not reproduced because reproducing them would violate the new isolation policy.

## Validation evidence

The focused positive suite ran inside the temporary `r30-net` Docker network
with PostgreSQL 18.7 and Valkey 9. The runner used the existing development
container image available locally (`penpotapp/devenv:latest`, Java 27) and the
Hosted job role `penpot_p0011b`; the exact
workflow digest was not available locally because its pull stalled, so hosted CI
must still validate the pinned image.

Runner command:

```text
docker run --rm --network r30-net \
  -v <checkout>:/workspace -v <gitlibs>:/root/.gitlibs -v <m2>:/root/.m2 \
  -w /workspace/backend penpotapp/devenv:latest \
  bash -lc 'clojure -M:dev:test --focus :backend-tests.rpc-organization-project-p0011b-disposable-test \
    --no-randomize --reporter kaocha.report/documentation'
```

Positive result:

- 3 tests, 76 assertions, 0 failures, 0 errors, exit code 0.
- PostgreSQL identity: `penpot_p0011b_qa1`; server version `180007`.
- PostgreSQL role: `penpot_p0011b`, matching the proposed Hosted job.
- Valkey readiness: live socket, `SELECT 14`, then `+PONG`.
- Both replacement tests executed; no zero-assertion test was accepted.

Negative guard runs returned nonzero before destructive reset for:

- missing `PENPOT_P0011B_ENABLE`;
- wrong P0011B database URI;
- wrong P0011B Valkey URI;
- missing `PENPOT_TEST_DATABASE_DISPOSABLE`;
- stopped PostgreSQL service;
- stopped Valkey service.

The stopped-service runs produced connection/DNS failures before any fixture
reset. A separate wrong-identity server with the exact approved URI was not
constructed because doing so would require changing the approved target topology;
the positive run verified the expected identity and PostgreSQL version branch.

Quality checks inside the development container:

- `cljfmt check --parallel=true src/ test/`: PASS.
- `clj-kondo --parallel --lint ../common/src/ src/`: PASS, 0 errors, 0 warnings.
- Workflow YAML parse with PyYAML: PASS.
- `git diff --check`: PASS.

The old restore rehearsal remains outside the `.*-test$` pattern. The shared job
skips only the P0011B disposable namespace and the existing P014A HTTP namespace;
the dedicated P0011B and P014A jobs retain explicit selection.

## Required hosted validation

Run the new `Backend P0011B Disposable Authorization` job on a hosted commit and
record:

- test and assertion totals;
- zero failures and zero errors;
- PostgreSQL 18 identity and version checks;
- Valkey logical database 14 isolation;
- shared Backend job still passing with the P0011B namespace skipped;
- P014A dedicated job still passing;
- no historical restore database access.

## Remaining risks and decisions

- A hosted positive run is required before this change can be marked complete.
- The repository's existing push trigger includes `development`; no trigger policy
  was changed by R30.
- Historical restore rehearsal remains manual and is not a substitute for the
  disposable automated assertions.
- Nitrate licensing remains unresolved.
- Team-derived runtime remains disabled.
- Issue #150 remains PARTIAL / NO-GO.
- Issue #151 was not started.

**Final status:** PARTIAL
