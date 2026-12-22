# LOGOS R46 — Final Local Release Qualification

**Issue:** #150
**Branch:** `development`
**Qualification date:** 2026-12-22
**Starting local SHA:** `4c918b347bfbb48cd456854fa69bca6404e072e1`
**Fresh remote SHA:** `01509b333175b00b941a61abe7e55ea21baf1f72`

## Scope and Git evidence

The outgoing chain is a fast-forward from the fresh `origin/development` SHA. The
working tree was clean before this report was created. The pre-existing untracked
R33 report remains untracked and was not included.

`git diff --check origin/development...HEAD` passed. `./scripts/check-commit`
passed with exit code 0 for each outgoing commit:

1. `5b75a9897fb5c4b11ab42ce5b85f9739423e721c` — `:books: Document R43 authorization release readiness`
   - `docs/reports/LOGOS_R42_HOSTED_BACKEND_CI_VERIFICATION.md`
   - `docs/reports/LOGOS_R43_ISSUE_150_READINESS_AND_NEXT_PHASE.md`
   - `docs/security/LOGOS_R43_ISSUE_150_AUTHORIZATION_READINESS_MATRIX.md`
2. `5e2752f3a047dec4729a006f1b302d6112b57b0c` — `:books: Document protected route authorization closure`
   - `docs/reports/LOGOS_R44_PROTECTED_ROUTE_AUTHORIZATION_HARDENING.md`
   - `docs/security/LOGOS_R44_PROTECTED_ROUTE_CLOSURE_MATRIX.md`
3. `65b50b263b0230e8041b29cdec23187c5e580aaf` — `:bug: Preserve governance access over direct Viewer grants`
   - `backend/src/app/rpc/permissions.clj`
   - `backend/test/backend_tests/rpc_organization_project_http_test.clj`
   - `docs/reports/LOGOS_R45_DIRECT_VIEWER_AND_COMMENT_HTTP_CLOSURE.md`
   - `docs/security/LOGOS_R44_PROTECTED_ROUTE_CLOSURE_MATRIX.md`
4. `4c918b347bfbb48cd456854fa69bca6404e072e1` — `:bug: Restore direct Project grant precedence`
   - `backend/src/app/rpc/permissions.clj`
   - `backend/test/backend_tests/rpc_organization_project_http_test.clj`
   - `docs/reports/LOGOS_R45B_AUTHORIZATION_PRECEDENCE_RECOVERY.md`
   - `docs/reports/LOGOS_R45_DIRECT_VIEWER_AND_COMMENT_HTTP_CLOSURE.md`
   - `docs/security/LOGOS_R44_PROTECTED_ROUTE_CLOSURE_MATRIX.md`

No rebase, amend, reset, push, workflow change, migration, deployment or
production activation was performed.

## Local test evidence

### Shared Backend suite

Topology: PostgreSQL 17 (`postgresql://postgres:5432/penpot_ci_qa1`, role
`penpot_test`) and Valkey 9 logical database 1 (`redis://redis/1`). The command
used the committed workflow skips for only P014A and P0011B:

```text
clojure -M:dev:test \
  --skip :backend-tests.rpc-organization-project-http-test \
  --skip :backend-tests.rpc-organization-project-p0011b-disposable-test \
  --reporter kaocha.report/documentation
```

Result: **1,972 tests, 10,528 assertions, 0 failures, exit 0**.

The first attempt was blocked by a missing `/tmp/penpot` directory and a
Ladybug extension download. The final run created the directory and used the
host proxy through Java proxy properties; it completed successfully.

### P014A Isolated HTTP

Topology: PostgreSQL 18 database `penpot_p014a_ci`, role `penpot_p014a`, Valkey
logical database 15, explicit disposable opt-in and identity checks, HTTP port
34530.

Result: **48 tests, 658 assertions, 0 failures, exit 0**.

### P0011B Disposable Authorization

Topology: PostgreSQL 18 database `penpot_p0011b_qa1`, role `penpot_p0011b`, Valkey
logical database 14, explicit disposable opt-in and identity checks.

Result: **4 tests, 81 assertions, 0 failures, exit 0**.

The current namespace exposes four tests and 81 assertions. This differs from
the historical 3-test/76-assertion baseline and must be reconciled with hosted
results; no test was suppressed locally.

### Additional regression coverage

The following focused command passed with **117 tests, 791 assertions, 0 failures,
exit 0**:

- Main Merge authorization and concurrency.
- Branch Review state and handoff rules.
- Organization Project permissions and negative authorization.
- Linked-library export authorization and export integrity.
- Native binfile compatibility.

The Branch Review HTTP namespace was also run with its explicit disposable
configuration: **5 tests, 80 assertions, 0 failures, exit 0**.

## Static and integrity checks

- `cljfmt check --parallel=true src/ test/`: passed.
- `clj-kondo --parallel --lint ../common/src/ src/`: passed, 0 errors and 0 warnings.
- `git diff --check`: passed.
- Outgoing `git diff --check origin/development...HEAD`: passed.
- All four outgoing commit messages passed `./scripts/check-commit`.

## Security invariants verified

The local evidence preserves the authorization order **Direct Project grant >
Organization governance > Team fallback (test-only)**.

- Owner/Admin governance access does not grant project administration.
- A direct Viewer grant can read governed content but cannot create files, list
grants or perform Main Merge.
- Main Merge remains gated by a direct Project edit grant.
- Direct Project grants take precedence in single and bulk resolution.
- Revoked membership and grants deny access.
- Cross-Organization access fails closed.
- Linked-library export denies unreadable libraries without partial archives.
- Team-derived runtime remains disabled; the negative runtime-flag test passed.
- R15 Main Merge authorization, R16 disposable guards and the R24/R30 three-job
topology remain unchanged.

## Remaining blockers and publication decision

The local R43–R45B chain is internally consistent and all required local suites
passed. This does not establish hosted qualification for the unpublished local
SHA. Human publication preflight must still verify the remote baseline,
fast-forward ancestry, branch protection and the three hosted jobs on the exact
published SHA. The P0011B count discrepancy must be checked against hosted
output.

Issue #150 remains **PARTIAL / NO-GO** because the broader product authorization
contract and Nitrate licensing blocker remain open. Issue #151 was not started.

**Recommendation: CONDITIONAL GO — HUMAN PUBLICATION PREFLIGHT REQUIRED**
