# LOGOS R25 — Shared Backend Failure Triage

**Issue:** #150
**Run:** 50727832674 (Attempt 1)
**Shared job:** 156534628104 — failed
**Dedicated P014A job:** 156534627491 — passed
**Repository HEAD:** 461899d2f9d04ce4746e306616fa7d59ae5f50f6
**Remote development SHA:** 461899d2f9d04ce4746e306616fa7d59ae5f50f6
**Working tree before this report:** clean

## Scope and evidence

The shared job ran 1,972 tests and 10,512 assertions, with eight
failures and one error. The dedicated P014A job ran 46 tests and 598
assertions with no failures.

The authoritative shared command was:

```text
clojure -M:dev:test --skip :backend-tests.rpc-organization-project-http-test \
  --reporter kaocha.report/documentation
```

The shared workflow does not set `LOGOS_P0011B_ISOLATED_JDBC_URL`.
The dedicated P014A job uses PostgreSQL 18 and is independent of the
shared PostgreSQL 17 service.

Focused local reproductions used disposable PostgreSQL 17 and Valkey 9
containers, with:

```text
PENPOT_TEST_DATABASE_DISPOSABLE=true
PENPOT_QA_ALLOW_DESTRUCTIVE_RESET=true
PENPOT_TEST_DATABASE_URI=postgresql://postgres:5432/penpot_ci_qa1
PENPOT_TEST_DATABASE_USERNAME=penpot_test
PENPOT_TEST_DATABASE_PASSWORD=penpot_test
PENPOT_TEST_REDIS_URI=redis://redis/1
```

No application, workflow, or test source was changed for this
investigation.

## A. RPC Management — VERIFIED ROOT CAUSE

**Tests**

- `backend-tests.rpc-management-test/clone-template`
- `backend-tests.rpc-management-test/clone-template-audit-events-carry-team-id`

**Hosted evidence**

- `clone-template`: expected five SSE events, received one `:error`
  event.
- The error was:
  `IllegalArgumentException: Don't know how to create ISeq from:
  org.postgresql.jdbc.PgArray`.
- Stack: `app.common.features/get-team-enabled-features`
  (`common/src/app/common/features.cljc:180`) called from
  `app.rpc.commands.management/clone-template`
  (`backend/src/app/rpc/commands/management.clj:609`).
- The audit test received no `create-file` events because import aborted
  before file creation.

**Source locations**

- `backend/src/app/rpc/commands/management.clj:598-609` loads the Team
  with `db/get-by-id` and passes the raw `features` value to
  `get-team-enabled-features`.
- `common/src/app/common/features.cljc:179-183` treats Team features as
  a Clojure collection.
- `backend/src/app/rpc/commands/teams.clj:100-105` and
  `backend/src/app/binfile/common.clj:176-180` show the existing
  PostgreSQL-array decoding contract.

**Local reproduction**

Command:

```text
clojure -M:dev:test --focus :backend-tests.rpc-management-test
  --no-randomize --reporter kaocha.report/documentation
```

Result: 15 tests, 124 assertions, 3 failures, exit code 3. The same
PgArray exception occurred in both clone-template paths.

**Classification**

The failure is a production code defect in the clone-template path. The
raw JDBC array is passed to feature resolution instead of being decoded.

**Minimal correction**

Use the established Team row decoder before feature resolution, or route
the lookup through the existing decoded Team helper. Preserve all
authorization checks and audit behavior.

**CTO approval:** required before implementation.

## B. RPC Project — VERIFIED ROOT CAUSE

**Test**

- `backend-tests.rpc-project-test/test-deletion`

**Hosted and local evidence**

After soft deletion, the test calls `get-project-files` and expects an
empty result. The RPC returns:

```text
:type :not-found
:code :object-not-found
:table :project
```

The stack is:

```text
app.db/get
app.rpc.commands.projects/get-read-permissions
app.rpc.commands.files/get-project-files
```

Local reproduction:

```text
clojure -M:dev:test --focus :backend-tests.rpc-project-test
  --no-randomize --reporter kaocha.report/documentation
```

Result: 10 tests, 56 assertions, 1 failure, exit code 1.

**Source locations**

- `backend/src/app/rpc/commands/projects.clj:76-83` uses
  `db/get`, whose default behavior excludes deleted rows.
- `backend/src/app/rpc/commands/files.clj:329-336` checks project read
  permissions before listing files.
- `backend/test/backend_tests/rpc_project_test.clj:218-226` expects a
  soft-deleted project to return an empty file list.
- `backend/test/backend_tests/rpc_project_test.clj:233-242` expects a
  hard-deleted project to return not-found.

**Classification**

This is a deterministic contract mismatch between soft-deletion behavior
and the read-permission lookup. It is not a database identity failure and
does not justify weakening authorization checks.

**Minimal correction**

Define an explicit post-soft-delete behavior for `get-project-files`.
If the intended contract is the current test, retain an authorization
context for the soft-deleted project while returning no files; keep
hard-deleted projects not-found. The implementation must not make deleted
objects generally readable.

**CTO approval:** required before implementation.

## C. CF6 deadlock probe — VERIFIED TEST-HARNESS TIMING FAILURE

**Test**

- `backend-tests.rpc-logos-cf6-deadlock-probe-test/owner-leave-team-vs-publishing-lock-order-can-deadlock`

**Hosted evidence**

At 04:28:54 UTC the test failed with:

```text
Publishing stand-in: :granted, expected SQLSTATE 40P01
leave-team: timeout
```

The PostgreSQL service log shows the first matching deadlocks only later,
from approximately 04:30:40 UTC onward. Those later entries are emitted
while the CF7 lock-order suite is running and therefore do not prove that
the CF6 test reached its intended cycle.

**Source locations**

- `backend/test/backend_tests/rpc_logos_cf6_deadlock_probe_test.clj:128-130`
  acquires the Publishing stand-in's Project lock.
- `backend/test/backend_tests/rpc_logos_cf6_deadlock_probe_test.clj:135-140`
  waits for `pg_stat_activity` to report the leave-team transaction as
  blocked.
- `backend/test/backend_tests/rpc_logos_cf6_deadlock_probe_test.clj:144-162`
  requests the second lock and requires a 40P01 result.

**Local reproduction**

Command:

```text
clojure -M:dev:test --focus :backend-tests.rpc-logos-cf6-deadlock-probe-test
  --no-randomize --reporter kaocha.report/documentation
```

Result: 1 test, 3 assertions, 2 failures, exit code 2. The same
`:granted` plus leave-team timeout occurred on PostgreSQL 17. The local
run did not produce a matching PostgreSQL deadlock entry.

**Classification**

The probe is timing/synchronization-sensitive. Its readiness predicate
does not establish that the leave-team transaction has acquired the
opposite lock before the holder requests the second lock. The hosted
failure itself is therefore not proof of an application concurrency
regression. The later hosted deadlocks belong to the CF7 lock-order suite,
which did exercise the expected Project/File lock cycle.

**Minimal correction**

Make the probe synchronize on an observable lock ownership condition,
rather than only a blocked-by observation, and keep the 40P01 assertion.
Add diagnostics that identify the participating backend PIDs and phase.

**CTO approval:** required before implementation.

## D. Legacy Organization Project isolated tests — VERIFIED CONFIGURATION GAP

**Tests**

- `backend-tests.rpc-organization-project-isolated-test/organization-project-creation-in-isolated-postgres`
- `backend-tests.rpc-organization-project-isolated-test/scoped-project-discovery-and-revocation-in-isolated-postgres`

**Source locations**

- `backend/test/backend_tests/rpc_organization_project_isolated_test.clj:31-32`
  contains the hardcoded isolated URI
  `jdbc:postgresql://127.0.0.1:5544/penpot_restore?user=navidrezadoost`.
- `backend/test/backend_tests/rpc_organization_project_isolated_test.clj:34-39`
  and `:119-123` guard the bodies with
  `when-let [uri (System/getenv "LOGOS_P0011B_ISOLATED_JDBC_URL")]`.
- `.github/workflows/tests-backend.yml:128-159` does not provide this
  variable and does not skip this namespace.
- `backend/tests.edn:2-6` auto-discovers every namespace matching
  `.*-test$`.

**Hosted and local evidence**

Both tests were reported as:

```text
Test ran without assertions. Did you forget an (is ...)?
```

The shared job therefore discovers and invokes the test vars, but the
conditional bodies do not execute when the environment variable is absent.
A local run without that variable reproduced exactly two no-assertion
failures: 2 tests, 2 assertions, exit code 2.

This is not successful coverage. It is a configuration gap caused by a
conditional test body and default Kaocha discovery.

**Minimal correction**

Choose an explicit topology for P0011B: provide a separately provisioned
isolated PostgreSQL service and opt-in variable, or move the namespace to
a dedicated job with a fail-closed validator. The hardcoded developer
restore endpoint must not become a shared CI fallback. The tests must
remain visible in required CI conclusions.

**CTO approval:** required before workflow or test-harness changes.

## E. RPC Documentation — VERIFIED ROOT CAUSE

**Test**

- `backend-tests.rpc-doc-test/doc-handler-returns-html-content-type`

**Hosted and local evidence**

The handler fails while rendering the method context with:

```text
:malli.core/invalid-schema
{:schema :app.rpc.permissions/schema:permissions
 :form   :app.rpc.permissions/schema:permissions}
```

Local reproduction:

```text
clojure -M:dev:test --focus :backend-tests.rpc-doc-test
  --no-randomize --reporter kaocha.report/documentation
```

Result: 2 tests, 19 assertions, 1 error, exit code 1.

**Source locations**

- `backend/src/app/rpc/commands/logos_branches.clj:54` imports
  `app.rpc.permissions` as `perms`.
- `backend/src/app/rpc/commands/logos_branches.clj:237-246` places
  `::perms/schema:permissions` in a Malli schema. This expands to a
  keyword reference.
- `backend/src/app/rpc/permissions.clj:20-27` defines
  `schema:permissions` as a value; it is not registered under that
  keyword.
- `backend/src/app/rpc/commands/files.clj:372-374` uses the value form
  `perms/schema:permissions`, which is the established pattern.
- `backend/src/app/rpc/doc.clj:46-51` resolves every method schema while
  building documentation, exposing the invalid reference.

**Classification**

This is a deterministic schema reference error in the Logos Branch
command metadata. It is independent of authorization runtime behavior,
but it prevents the documentation handler from building its response.

**Minimal correction**

Replace the keyword-style reference with the actual schema value or
register the schema explicitly under a keyword, following the repository's
existing schema convention. Do not change the permission fields or their
authorization meaning.

**CTO approval:** required before implementation.

## Safety and scope conclusions

- R15 Main Merge authorization remains unchanged.
- R16 disposable database and Valkey guards remain unchanged.
- R20 sanitized diagnostics remain present.
- R24 dual-job P014A topology remains intact.
- Team-derived runtime remains disabled.
- No test was excluded or weakened by this investigation.
- No production or workflow file was modified.
- Issue #150 remains **PARTIAL / NO-GO**.
- Issue #151 was not started.

## Recommended implementation order

1. Correct the raw PostgreSQL array handling in clone-template and rerun
   management tests.
2. Resolve the soft-delete read contract for get-project-files without
   broadening access to deleted objects.
3. Repair the CF6 synchronization probe while preserving its deadlock
   assertion.
4. Give P0011B an explicit isolated CI topology and fail-closed opt-in.
5. Correct the Logos Branch Malli schema reference and rerun documentation
   generation tests.

All five correction scopes need separate CTO approval. This R25 task
authorized investigation and documentation only.

**Investigation status: COMPLETE**

