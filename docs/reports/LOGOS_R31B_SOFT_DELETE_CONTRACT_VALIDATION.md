# LOGOS R31B — Soft-Delete Contract Validation

**Issue:** #150
**Branch:** `development`
**Starting SHA:** `e55e062857246f3276e55b225d50844652d85510`
**Remote SHA observed:** `461899d2f9d04ce4746e306616fa7d59ae5f50f6`
**Status:** COMPLETE — approved contract correction validated locally.

## Approved contract

The CTO-approved Option A is represented: ordinary Project/File reads fail
closed for soft-deleted, hard-deleted, nonexistent, unauthorized, and disabled
or archived Organization Projects. Trash and recovery remain separate
permission-gated APIs. No production permission predicate was changed.

## Test correction

`backend/test/backend_tests/rpc_project_test.clj:218-228` now checks the actual
RPC error after soft deletion:

```clojure
:type :not-found
:code :object-not-found
```

The existing hard-delete not-found assertion remains unchanged at
`backend/test/backend_tests/rpc_project_test.clj:235-244`.

Before this correction, the historical test expected an empty vector and failed
against the approved fail-closed implementation. The correction asserts the
security contract instead of changing production behavior.

## Validation evidence

The shared focused suites used disposable PostgreSQL 17.12 and Valkey 9
containers with `PENPOT_FLAGS=enable-backend-asserts`,
`PENPOT_TEST_DATABASE_DISPOSABLE=true`, and
`PENPOT_QA_ALLOW_DESTRUCTIVE_RESET=true`.

The Organization HTTP suite used the dedicated isolated topology:

- PostgreSQL 18.7, database `penpot_p014a_ci`, role `penpot_p014a`.
- Valkey 9, logical database 15.
- Explicit `PENPOT_P013BE_HTTP_ENABLE=1` and
  `PENPOT_P014A_HTTP_ENABLE=1`.
- Expected database and Redis URIs matched the runtime URIs exactly.
- HTTP port `34530`.
- The suite's PostgreSQL version, database identity, and migration guards ran
  before the HTTP runtime and destructive fixtures.

| Suite | Result |
|---|---|
| `backend-tests.rpc-project-test` | **10 tests, 57 assertions, 0 failures, 0 errors, exit 0** |
| `backend-tests.rpc-organization-project-permissions-test` | **10 tests, 47 assertions, 0 failures, 0 errors, exit 0** |
| `backend-tests.rpc-file-test/deleted-files-permanently-delete` | **1 test, 15 assertions, 0 failures, 0 errors, exit 0** |
| `backend-tests.rpc-file-test/restore-deleted-files` | **1 test, 16 assertions, 0 failures, 0 errors, exit 0** |
| `backend-tests.rpc-file-test/restore-deleted-files-and-projets` | **1 test, 22 assertions, 0 failures, 0 errors, exit 0** |
| `backend-tests.rpc-organization-project-http-test` | **46 tests, 598 assertions, 0 failures, 0 errors, exit 0** |

Focused commands used the repository Kaocha runner with
`--no-randomize --reporter kaocha.report/documentation`. The HTTP command was:

```text
clojure -M:dev:test --focus :backend-tests.rpc-organization-project-http-test \
  --reporter kaocha.report/documentation
```

The HTTP suite includes
`soft-deleted-organization-project-revokes-direct-file-and-project-access`,
which confirms that soft deletion revokes ordinary Project and File reads even
for a previously granted reader.

## Quality checks

- `git diff --check`: passed.
- Container `cljfmt check --parallel=true src/ test/`: passed; all source files
  formatted correctly.
- Container `clj-kondo --fail-level error --config-dir ../.clj-kondo
  --lint ../common/src src/`: passed; 0 errors and 0 warnings.

The host does not have `cljfmt` or `clj-kondo` installed; the checks ran inside
the repository development container.

## Authorization and recovery boundaries

Only the approved assertion in `rpc_project_test.clj` and this report changed.
No production authorization code, permission predicate, workflow, migration,
or unrelated test assertion changed. The passing suites retain coverage for:

- active authorized reads;
- soft-deleted and hard-deleted ordinary reads returning not-found;
- nonexistent and unauthorized objects remaining non-enumerable;
- stale Organization Project grants being denied after soft deletion;
- Team-only access not enabling Organization Project content;
- separate Trash listing and permanent deletion;
- authorized file and Project recovery.

The R15 Main Merge rule, R16 isolation guards, R24/R30 CI topology, and
Team-derived runtime remain unchanged. Nitrate licensing remains unresolved.
Issue #150 remains **PARTIAL / NO-GO** and Issue #151 was not started.

## Hosted CI requirements

The local validation is complete. Hosted CI must still run the committed test
correction on the canonical development branch and report its own result. The
agent does not push or claim hosted CI success from this local evidence.
