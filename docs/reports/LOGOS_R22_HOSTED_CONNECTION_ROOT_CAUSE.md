# LOGOS R22 — Hosted Connection Root Cause

**Date:** 2026-12-21
**Issue:** #150
**Branch:** `development`
**Published baseline:** `8513facf3ddc24501a960e92f4d645e1bb0d106d`
**Status:** **PARTIAL — correction and disposable integration validation passed; hosted rerun remains required**

## Hosted evidence

GitHub Actions run `50716029964`, attempt `1`, job `156497288346` failed in
`Tests` during the `backend-test-suite` phase. PostgreSQL and Valkey readiness,
formatting and linting passed. The persisted diagnostics artifact reported:

- Exception: `java.net.ConnectException`
- Cause: `Connection refused (connect failed)`
- Endpoint candidate: `127.0.0.1:5544`
- Test outcome: `failure`
- Artifact: `backend-ci-diagnostics-50716029964-1`

The hosted log does not name the test namespace. The stack contains
`app.migrations`, `app.db/pool` and Java socket frames, so the refusal occurred
while an HTTP test runtime was starting its database-backed system. The exact
suite cannot be proven from the retained report because the fixture failed before
a test name was emitted.

## Source cause

The Backend workflow configured only the P016 HTTP variables and the standard CI
variables. It did not configure the P013C or P017A HTTP database and Valkey
variables in the `Tests` environment.

Two auto-discovered HTTP suites therefore had executable local fallbacks:

- `backend/test/backend_tests/rpc_logos_main_merge_http_test.clj:51-62`
  falls back to `postgresql://127.0.0.1:5544/penpot_p013c_http` and a local
  Valkey URI.
- `backend/test/backend_tests/rpc_binfile_export_http_test.clj:60-69`
  falls back to `postgresql://127.0.0.1:5544/penpot_p017a_http_export` and a
  local Valkey URI.

Both suites initialize their Integrant runtime before tests:

- Main Merge HTTP: `rpc_logos_main_merge_http_test.clj:117-135`
- Binfile export HTTP: `rpc_binfile_export_http_test.clj:117-133`

The fallback matches the hosted artifact candidate and explains the refused
connection for either suite. The exact first failing namespace remains
uncertain between these two suites because the hosted stack did not include the
namespace name.

## Binfile admin fixture cause

The Binfile HTTP fixture derives its test email from `PENPOT_ADMINS` at
`backend/test/backend_tests/rpc_binfile_export_http_test.clj:74-75`. The runtime
reads the same environment variable into `:admins` through the standard
`app.config/read-config` prefix decoder. Before this correction, the workflow
did not set `PENPOT_ADMINS`. The fixture therefore created
`p017a-admin@example.test`, while `app.http.debug/authorized?` saw an empty admin
set and correctly returned `only-admins-allowed`.

The minimal correction adds
`PENPOT_ADMINS: "p017a-admin@example.test"` to the Backend `Tests` environment.
No production authorization code or trusted-export marker handling changed.

`rpc_organization_project_http_test.clj` also contains historical loopback
fallback declarations at lines 70-90, but its `validate-isolated-target!` guard
requires an explicit enable variable before its database connection at lines
100-115. It was not identified as the source of this `ConnectException`.

## Correction prepared

`.github/workflows/tests-backend.yml` now supplies the approved disposable CI
endpoint to both suites:

- `PENPOT_ADMINS`
- `PENPOT_P013C_HTTP_DATABASE_URI`, username, password and Valkey URI
- `PENPOT_P017A_HTTP_DATABASE_URI`, username, password and Valkey URI

All values point to the existing CI services:

- PostgreSQL: `postgresql://postgres:5432/penpot_ci_qa1`
- Valkey: `redis://redis/1`

This removes the hosted local-loopback fallback without changing application
code. The existing `PENPOT_TEST_DATABASE_DISPOSABLE`, database identity checks,
expected PostgreSQL port, Valkey consistency checks and destructive reset guards
remain unchanged.

## Validation

- Workflow endpoint static validation: PASS, exit `0`
- Workflow YAML parse: PASS, exit `0`
- `git diff --check`: PASS, exit `0`
- Production Backend source diff: none
- Local Clojure namespace load with the repository default JDK 21: BLOCKED
  before startup because that JVM rejected
  `--sun-misc-unsafe-memory-access=allow`.
- Local Clojure namespace load with the installed JDK 27: PASS; both affected
  namespaces loaded successfully.
- Database guard tests: PASS, `5 tests, 10 assertions`, exit `0`.
- HTTP target guard tests: PASS, `6 tests, 12 assertions`, exit `0`.
- Disposable integration network: PASS. Temporary Docker network
  `logos-r22d-net` used PostgreSQL 15 and Valkey 9 with no persistent volume.
- Live PostgreSQL identity: database `penpot_ci_qa1`, role `penpot_test`, TCP
  port `5432`.
- Live Valkey identity: hostname `redis`, logical database `/1`, `PONG`.
- Main Merge HTTP: PASS, `6 tests, 79 assertions`, exit `0`.
- Binfile Export HTTP before the admin correction: FAIL, `7 tests, 32
  assertions`, exit `4`, with the four downstream `only-admins-allowed`
  failures described above.
- Main Merge HTTP after the correction: PASS, `6 tests, 79 assertions`, exit
  `0`.
- Binfile Export HTTP after the correction: PASS, `7 tests, 32 assertions`,
  exit `0`.
- The passing Binfile run covered anonymous denial, non-admin denial and the
  configured admin trusted-export path. The direct trust-boundary suite also
  passed: `13 tests, 85 assertions`, exit `0`.
- Both affected namespaces loaded successfully in the JDK 27 container.
- The test runner configuration in `backend/tests.edn` defines one unit test
  suite without a parallel executor; resets are serialized by the test
  fixtures. No concurrent suite interference was observed in the focused runs.
- Focused formatting: PASS, `cljfmt check` exit `0`.
- Focused lint: PASS, `clj-kondo` exit `0`; four pre-existing warnings, zero
  errors.
- Workflow endpoint static validation: PASS, exit `0`.
- Workflow YAML parse: PASS, exit `0`.
- `git diff --check`: PASS, exit `0`.
- Production Backend source diff: none.

All required local focused tests and safety checks now pass. Hosted CI has not
rerun against this change, so publication readiness still requires a human push
and verification of the hosted Backend result.
The local JVM issue is an environment compatibility issue, not a source-level
connection correction: the repository's development alias requires JDK 24+
behavior, while the default local `java` is JDK 21; JDK 27 is installed and
loads the namespaces successfully.

## Security boundaries

R15 Main Merge authorization is unchanged. R16 disposable database and Valkey
safety controls remain active. No permissive database fallback was added, no test
was excluded, and no production code changed. Team-derived runtime remains
disabled. Nitrate licensing remains unresolved. Issue #150 remains
`PARTIAL / NO-GO`. Issue #151 was not started.
