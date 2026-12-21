# LOGOS R29 — P0011B Isolated Coverage Design

**Issue:** #150
**Branch:** `development`
**Starting local SHA:** `dc9fe094ddff3e334ce6455077cacf4bd15c7d20`
**Fresh remote development SHA:** `461899d2f9d04ce4746e306616fa7d59ae5f50f6`
**Status:** COMPLETE — design investigation only

## Preflight and discovery evidence

The checkout is on `development` at the expected R28B commit. The working
 tree was clean before this report. R25 through R28B remain in local history,
and the fresh remote reference is compatible with the local history. No test,
production or workflow source was changed.

A safe discovery run used a disposable PostgreSQL 17 and Valkey 9 network
without `LOGOS_P0011B_ISOLATED_JDBC_URL`. Kaocha loaded both P0011B tests but
reported:

```text
2 tests, 2 assertions, 2 failures
Test ran without assertions. Did you forget an (is ...)?
```

This confirms that the environment gate is a runtime conditional, not a test
selection boundary. The normal backend suite can therefore emit failures for
these tests while executing no P0011B assertions.

## Legacy P0011B inventory

Source: `backend/test/backend_tests/rpc_organization_project_isolated_test.clj`.

| Test | Static assertions | Required data |
| --- | ---: | --- |
| `organization-project-creation-in-isolated-postgres` | 15 | Active organization owner, active Team owner/editor, existing schema and migration state |
| `scoped-project-discovery-and-revocation-in-isolated-postgres` | 47 | Active organization owner, existing unscoped Project and File, external profile, Team membership and grant rows |

The suite contains 62 assertions when the gate is enabled.

### Hardcoded target and identity checks

Both tests require the exact value:

```text
jdbc:postgresql://127.0.0.1:5544/penpot_restore?user=navidrezadoost
```

They also assert:

- PostgreSQL port `5544`.
- Database name `penpot_restore`.
- Data directory `/home/navidrezadoost/.local/state/logos-penpot-native/p0-010a-restore/pgdata`.

The URI, database name, username, port and filesystem path are tied to one
operator's restored workstation. A hosted runner cannot safely satisfy this
contract. The path also exposes a personal filesystem layout in executable
test code.

### Restore-dependent rows

The first test selects an existing active organization owner and an editable
Team, then creates an Organization Project. It depends on pre-existing:

- `logos_organization` and `logos_organization_member` rows;
- an active owner membership;
- `team_profile_rel` rows with owner/admin/edit authority;
- current migrations and all referenced Project tables.

The second test selects an existing active organization owner, an existing
unscoped Project and File in that Team, and a profile outside the Team. It
then changes organization scope and exercises discovery, duplication, move,
asset access, comments, search, direct Project grants, Team membership,
organization disable/archive, soft deletion and grant revocation.

These are stateful restore assumptions. A newly migrated empty database has
none of the candidate rows, so the tests would not merely need a URI change;
they would need fixture construction.

### Transactions and destructive statements

Both tests use a direct JDBC connection, disable auto-commit and call
`.rollback` in `finally`. Within that transaction they perform writes and
potentially destructive statements, including:

- `UPDATE project SET organization_id = ...`;
- `DELETE FROM project_profile_rel`;
- `DELETE FROM team_profile_rel` through direct inserts/deletes;
- organization status changes to `disabled`, `archived` and back to `active`;
- temporary File soft deletion;
- Project, Team and File creation through command helpers.

Rollback limits database changes for the current connection, but the tests
still execute against a persistent restore database and depend on its
contents. Non-database effects are stubbed or inspected as helper predicates;
they are not a substitute for isolated database identity checks.

## Coverage mapping

| Historical requirement | P0011B evidence | Safe automated replacement |
| --- | --- | --- |
| Organization Project creation authorization | Owner creates; feature-disabled path; unauthorized profile denied; no row written | Fresh owner/admin/member fixtures; RPC-level allow/deny and row-count checks |
| Project visibility and discovery | `has-read-permissions?`, `get-projects`, `get-all-projects`, by-id asset route | Fresh scoped Project/File and explicit discovery/read assertions |
| Membership and direct grant revocation | Team-only access denied; direct Project grant enables access; deleting grant removes access | Fresh external profile, grant, revoke and post-revoke checks |
| Cross-scope isolation | Organization-scoped Project hidden from Team routes, search, comments, assets and native duplication | Fresh organization, Team, Project and File with cross-scope negative matrix |
| Organization lifecycle | Disabled and archived organization hide Project/File access | Fresh status transitions and read/search/asset denial checks |
| Migration/restore compatibility | Exact old database, port and data-directory assertions | Separate migration rehearsal job with a generated disposable restore, not normal CI |

P014A overlaps with Organization Project creation, governance, explicit grants,
scoped discovery, disabled organizations and direct HTTP asset behavior. It
does not automatically replace P0011B because P0011B additionally covers
legacy direct command paths, native duplication/move rejection, comments and
search helpers, Team statistics, deleted-file listing and the restore-data
compatibility claim. Coverage must be mapped test by test rather than assumed
from namespace names.

## Strategy comparison

### A. Rebuild with fresh disposable fixtures

**Coverage:** Highest for current authorization and isolation behavior. The
existing 62 assertions can be retained or split into focused tests after
replacing candidate-row queries with explicit fixture builders.

**Security:** Strong. The tests use a run-owned database and can reuse the
R16 disposable identity guard. No personal path or persistent restore is
needed.

**Database/version:** Use the same PostgreSQL version required by the covered
runtime. PostgreSQL 18 is preferred if the tests share P014A infrastructure;
PostgreSQL 17 is acceptable only for behavior that has no version gate.

**Cost and assumptions:** More implementation work. Fixtures must create
profiles, Teams, organization memberships, Projects, Files and grants in a
known order, and must clean object-store state. Migration compatibility is
validated by the normal test bootstrap rather than an old snapshot.

### B. Dedicated isolated CI job with the legacy restore

**Coverage:** It can run the existing 62 assertions with minimal source
change, but only if CI provisions a complete restore image and matching
historical rows.

**Security:** High risk unless the restore is generated for each run, has a
unique role/database, has no persistent volume, and has fail-closed checks for
identity, disposable authorization and migration state. The current hardcoded
loopback URI and personal data directory are unacceptable in hosted CI.

**Database/version:** The job must pin the restore PostgreSQL version and
schema snapshot. A plain `postgres:18` service is not enough because the tests
need populated historical rows.

**Cost and assumptions:** Highest startup and maintenance cost. CI must build,
load and verify a restore artifact on every relevant run. A stale snapshot can
make authorization results misleading.

### C. Keep restore tests manual and add equivalent automated coverage

**Coverage:** Suitable for backup/migration rehearsal, but manual execution
cannot satisfy required automated P0011B authorization coverage. It must be
paired with Strategy A for CI.

**Security:** Safer for the historical restore when run by an operator under
the existing recovery-drill controls, but it remains unsuitable as a hosted
CI dependency.

**Cost and assumptions:** Lowest immediate code cost, with ongoing operator
cost and weak release evidence if the automated replacement is incomplete.

## Recommended topology

Adopt **A plus C**:

1. Replace the legacy conditional tests with fresh-fixture automated coverage
   in a dedicated P0011B test namespace or a staged refactor of the current
   namespace.
2. Run that namespace in its own required Backend job, separate from the
   PostgreSQL 17 shared suite and separate from P014A's HTTP job when service
   versions or ports differ.
3. Provision a unique disposable PostgreSQL database, role and Valkey logical
   database. Pass explicit URI, credential and opt-in values through the job.
4. Reuse fail-closed identity checks: expected database, expected port,
   server version, migration registry and disposable authorization must be
   verified before any reset or destructive fixture.
5. Keep the historical `penpot_restore` path only in an operator-run
   migration/restore rehearsal. It must not be a required hosted CI input.
6. Make the new P0011B job required for the same `development` and pull-request
   paths as the other Backend jobs. Do not exclude coverage; schedule it on a
   dedicated service instead.

The smallest implementation scope is a test-only fixture refactor, a new
fail-closed target validator using CI-owned values, and one workflow job plus
its report. Production authorization, migrations and application lock code
are outside scope.

## Required validation

Before implementation is accepted:

- Run every replacement P0011B test with explicit fixture data and record
  test/assertion counts.
- Run negative authorization cases for outsider, Team-only, organization
  member, revoked grant, disabled organization and archived organization.
- Prove no destructive reset runs before database identity and opt-in checks.
- Prove no developer restore path, personal directory or persistent volume is
  reachable from the hosted job.
- Run P014A and shared Backend jobs unchanged and compare overlap coverage.
- Run formatting, lint, YAML validation and `git diff --check`.
- Verify hosted jobs on the exact commit and configure required checks through
  the repository owner.

## Open risks and CTO decisions

1. CTO must choose whether to refactor the existing namespace or add a new
   P0011B replacement namespace while retaining the old restore rehearsal.
2. CTO must approve the minimum fixture matrix and whether PostgreSQL 18 is
   required for all P0011B cases.
3. The team must decide whether migration/restore rehearsal is scheduled CI or
   an operator-run release gate. It cannot replace automated authorization
   coverage.
4. Object-store and webhook side effects need explicit test doubles or
   run-owned storage cleanup in the replacement harness.
5. P014A overlap must be tracked in a test-to-requirement matrix so removal of
   a legacy assertion does not silently reduce coverage.

R15 Main Merge authorization, R16 isolation guards and the R24 dual-job
topology remain unchanged. Team-derived runtime remains disabled. Nitrate
licensing remains unresolved. Issue #150 remains **PARTIAL / NO-GO** and
Issue #151 was not started.
