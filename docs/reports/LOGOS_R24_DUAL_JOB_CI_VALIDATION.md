# LOGOS R24 — Dual-Job Backend CI Validation

**Date:** 2026-12-21
**Issue:** #150
**Branch:** `development`
**Baseline:** `ae500a7394a1e79ba92a550bd3d1d2662714b4e9`
**Status:** **COMPLETE — local topology validated; hosted rerun required**

## Scope

R24 separates the PostgreSQL 17 shared Backend suite from the P014A
Organization Project HTTP suite, which requires PostgreSQL 18 or newer. The
change is limited to `.github/workflows/tests-backend.yml` and the R23/R24
reports. No production code, authorization rule, migration or test assertion
changed.

## Workflow changes

The existing `test-backend` job keeps PostgreSQL 17, Valkey 9, its disposable
database identity checks, P016/P013C/P017A environment and R20 diagnostics. Its
test command now skips only the P014A namespace at workflow line 158:

```text
clojure -M:dev:test --skip :backend-tests.rpc-organization-project-http-test
  --reporter kaocha.report/documentation
```

The new `test-p014a-http` job starts at workflow line 323. It uses:

- `postgres:18` with role `penpot_p014a` and database `penpot_p014a_ci`;
- Valkey 9 logical database 15;
- `PENPOT_TEST_DATABASE_DISPOSABLE=true` and destructive-reset authorization;
- matching P013BE/P014A database and Valkey URIs;
- `PENPOT_P013BE_HTTP_ENABLE=1` and `PENPOT_P014A_HTTP_ENABLE=1`;
- HTTP port `34530`;
- the focused command at workflow line 442:
  `--focus :backend-tests.rpc-organization-project-http-test`;
- a sanitized failure summary and three-day artifact retention.

Both jobs remain under the same push and pull-request triggers and path
filters. The `development` push trigger is retained at workflow line 23.

## Selection proof

The repository's Kaocha 1.91.1392 filter plugin was loaded against the actual
`backend/tests.edn` configuration. After post-load filtering:

| Selection | P014A testables | Total testables |
| --- | ---: | ---: |
| Shared `--skip :backend-tests.rpc-organization-project-http-test` | 0 | 2,102 |
| Dedicated `--focus :backend-tests.rpc-organization-project-http-test` | 47 | 48 |

The focused run therefore contains the P014A namespace and its 47 test vars,
with no other namespace. The shared run retains the rest of the discovered
suite. `--print-test-plan` was not used as the selection proof because Kaocha
prints its pre-filter plan for that option.

## Local service validation

### Dedicated PostgreSQL 18 job

A temporary Docker network ran PostgreSQL `18.7` and Valkey 9 with the
dedicated role, database and logical index. The P014A command passed:

- 46 tests;
- 598 assertions;
- 0 failures;
- exit code 0.

The acceptance fixture validated the database identity, PostgreSQL
`server_version_num=180007`, migration registry and Valkey URI before starting
the HTTP runtime or running the destructive reset fixture.

### Shared PostgreSQL 17 regression

A temporary PostgreSQL 17 and Valkey 9 network ran the existing Branch Review
HTTP namespace with the shared disposable configuration:

- 5 tests;
- 80 assertions;
- 0 failures;
- exit code 0.

This confirms that the shared service contract remains usable after the
selection boundary is introduced. The full shared suite still requires the
hosted job for final evidence.

An additional full shared-suite attempt reached
`backend-tests.graph-binder-gate-test` and then stopped because Ladybug tried
to download its JSON extension from `extension.ladybugdb.com` and the local
runner could not establish that connection. This is an infrastructure
dependency failure outside the R24 workflow change; it is recorded rather than
treated as a passing full-suite result.

### Negative safety checks

The focused P014A command failed before runtime startup when:

- the expected database URI differed from the configured URI (exit code 1,
  `Organization HTTP test requires its designated loopback database`);
- the required database host was unavailable (exit code 1,
  `UnknownHostException`).

The earlier missing-opt-in guard also failed before any reset with
`Set PENPOT_P014A_HTTP_ENABLE=1`. These checks preserve fail-closed target
validation and show that destructive reset does not run before identity checks.

## Diagnostics and security boundaries

The shared R20 sanitized EDN diagnostics remain unchanged. Both jobs now use
the documentation reporter, which exposes namespace and test names needed to
identify failure markers. The dedicated job writes only approved target labels,
exception class, sanitized message, cause and phase values to its artifact.
URI credentials and secret-like values are redacted.

Team-derived runtime remains disabled. R15 Main Merge authorization remains
enforced. Nitrate licensing remains an explicit blocker. No production rollout,
migration, branch, pull request or push occurred. Issue #150 remains
`PARTIAL / NO-GO`; Issue #151 was not started.

## Branch protection and required checks

Read-only GitHub API checks returned:

- branch protection for `development`: HTTP 404, `Branch not protected`;
- repository rulesets: an empty list.

No required-check enforcement was configured or claimed. A human repository
owner must decide and configure the two Backend jobs as required checks before
publication. The workflow itself cannot prove that repository setting.

## Remaining work

1. Run the changed workflow on hosted CI and verify both jobs on the exact
   commit.
2. Confirm PostgreSQL 18 service startup and P014A migrations on GitHub
   Actions.
3. Investigate the three previously unowned F markers and PostgreSQL cleanup
   lock/FK messages only after the new topology produces namespace-level
   evidence.
4. Configure required checks through the repository owner if publication is
   approved.
