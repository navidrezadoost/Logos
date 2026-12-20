# LOGOS R12 Nitrate Readiness and Safe Scope Reconciliation Report

**Reference:** GitHub Issue #150
**Branch:** `development`
**Baseline:** `89fa15f9bd022a5b70a4f1315da784b19c08cf27`
**Execution mode:** Read-only verification and local diagnostic
**Execution date:** 2026-12-20

## Result

**Status: PARTIAL**

The canonical `development` checkout and published R11 baseline were verified.
The repository exposes the supported activation-code flow and the Admin Console
connectivity API, but it does not contain an isolated license manager, a test
license, or a documented local license bootstrap. No activation code was
available, and no licensed mutation was attempted. Live Team move, detach,
retry, idempotency, and cross-store atomicity remain blocked.

A reusable, bounded, read-only reconciliation helper was added at
`app.rpc.logos-team-scope-reconciliation`. It reads active local Team grants,
Project and Organization lifecycle state, and Team lifecycle state from
PostgreSQL. It uses the existing `app.nitrate/call` client for one batched
`get-teams-organizations` read and classifies each row as `MATCH`, `MISMATCH`,
`UNKNOWN`, or `ERROR`. It never writes to PostgreSQL or Nitrate and does not
change the existing resolver or Team runtime gate.

## Supported licensing route

The source provides two legitimate product flows:

1. `get-nitrate-activation-code-request` creates an operator request payload
   from the Nitrate instance identity.
2. `redeem-nitrate-activation-code` submits an operator-provided activation
   code through the existing Nitrate client.

These are the only supported activation mechanisms found in the checkout. The
local environment contains the Admin Console shared-key setting and the
official Admin Console image reference, but no license-manager service,
license fixture, or trusted activation code. The R11 disposable Admin Console
therefore remains unlicensed. Forged signatures, direct database license rows,
validator bypasses, production credentials, and fake integrated results were
not used.

## Diagnostic contract

`get-report` is an explicit operator-invoked function. It accepts a profile id,
an optional Project id, and a maximum row count capped at 1,000. It performs
only read operations:

- local active `logos_project_team_grant` rows;
- Project deletion state and Organization status;
- Team deletion state;
- one batched Nitrate Team-to-Organization lookup through `app.nitrate/call`.

Network failures, timeouts, unavailable Nitrate, missing scope, and inactive
external Organizations become `UNKNOWN`. Invalid Nitrate scope data becomes
`ERROR`. Different Organization ids become `MISMATCH`. A matching active scope
becomes `MATCH`. Output contains ids, lifecycle states, classifications,
reasons, counts, and truncation state; it does not include headers, shared
keys, response bodies, or credentials.

The existing `app.rpc.permissions` resolver remains the authorization boundary.
The diagnostic is independent of the frontend and makes no atomicity,
revocation-race, or production-rollout claim.

## Automated evidence

Command, run from `backend/`:

```text
JAVA_HOME=/usr/lib/jvm/java-27-openjdk \
PATH=/usr/lib/jvm/java-27-openjdk/bin:$PATH \
PENPOT_FLAGS=enable-backend-asserts \
PENPOT_TEST_DATABASE_DISPOSABLE=true \
PENPOT_TEST_DATABASE_URI=postgresql://127.0.0.1:5432/logos_i150_r6_20261220 \
PENPOT_TEST_DATABASE_USERNAME=logos_test \
PENPOT_TEST_DATABASE_PASSWORD=logos_test_only \
PENPOT_TEST_REDIS_URI=redis://127.0.0.1:6389/1 \
clojure -M:dev:test \
  --focus backend-tests.logos-team-scope-reconciliation-test
```

Result: **4 tests, 9 assertions, 0 failures**.

The tests cover matching and different Organization ids, missing scope,
invalid scope, inactive external Organization, bounded output, truncation, and
one batched Nitrate read. They use controlled read responses and do not claim
licensed Nitrate integration.

`git diff --check` passed. Host `clj-kondo` and `cljfmt` binaries are not
installed, so host lint and format checks are unverified. The supported
container checks from R11 remain the last authoritative repository-wide format
and lint evidence.

## Proven and blocked boundaries

| Boundary | Result |
|---|---|
| Branch and R11 baseline | Proven: local and remote `development` both at `89fa15f...` |
| Read-only local reconciliation logic | Proven by 4 tests / 9 assertions |
| Existing Nitrate client and auth path | Proven by source integration; no mutation performed |
| Live Team scope lookup against licensed Nitrate | Blocked: no supported license bootstrap or activation code |
| Team move/detach mutation | Blocked by license; not attempted |
| Nitrate/PostgreSQL distributed atomicity | Unproven and out of scope for this read-only increment |
| Explicit `logos_project_team_grant` revocation versus Merge | Unproven; separate Merge authority remains required |
| Team-derived runtime access | Disabled; unchanged |

No frontend changes, schema migrations, activation-code submissions, license
writes, remote changes, branches, issues, or Pull Requests were created.


## R13 correction note

R13 corrected the original reconciliation helper without changing its read-only
contract. Nitrate failures now remain typed service failures and classify every
affected grant as `UNKNOWN / nitrate-unavailable`; missing successful Team data
remains `UNKNOWN / nitrate-team-scope-missing`; malformed scope is
`ERROR / nitrate-scope-invalid`; inactive external Organizations remain
`UNKNOWN`; and organization differences remain `MISMATCH`.

The PostgreSQL query now uses bounded `limit + 1` lookahead and left joins, so
revoked grants are excluded by status while deleted Projects, inactive
Organizations, deleted Teams, and missing local references are surfaced with
explicit lifecycle classifications. Limit values are validated from 1 through
1,000.

R13 evidence is separate from the R12 unit result: 9 tests / 35 assertions
passed, including real PostgreSQL execution on a disposable database with
migration 0170, Project filtering, deterministic order, revoked-row exclusion,
lookahead truncation, missing local-reference classification, and a controlled
Nitrate exception through the actual `get-report` path. The existing Project
permission suite passed 10 tests / 47 assertions.

The helper is not registered as an RPC or HTTP endpoint. It has no trusted public
caller; operator use requires direct trusted backend tooling. A caller-supplied
profile id therefore cannot expose a public inventory endpoint.
