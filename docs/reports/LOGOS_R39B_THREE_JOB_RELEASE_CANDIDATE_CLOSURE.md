# LOGOS R39B — Three-Job Backend Validation and Local Release Candidate

**Date:** 2026-12-21
**Branch:** `development`
**Starting HEAD:** `70b8587d5f8b95e70292b431efaae931b5c9457e`
**R38 commit:** `7029433402f775e5852ea8471b605a3a87dc4756`
**R39 commit:** `1993bae3436fba662a91f8117fb8eb7c1a9b345d`
**Final local HEAD:** `1993bae3436fba662a91f8117fb8eb7c1a9b345d`

## Classification

**COMPLETE / READY FOR PRE-PUSH AUDIT**

The final local source was validated against all three backend job topologies.
R38 and R39 were committed as two scoped local commits. No push, deployment,
production activation, Team-derived runtime enablement, or Issue #151 work
occurred.

## Validation evidence

### Shared Backend job

Disposable services: PostgreSQL 17 (`postgres:17`, database
`penpot_ci_qa1`, role `penpot_test`) and Valkey 9 (`redis`, logical DB 1).

Command:

```text
clojure -M:dev:test --skip :backend-tests.rpc-organization-project-http-test \
  --skip :backend-tests.rpc-organization-project-p0011b-disposable-test \
  --reporter kaocha.report/documentation
```

Environment included the disposable database authorization, `PENPOT_ADMINS`,
the P013C/P016/P017A HTTP identities, and the two intentional isolated-suite
exclusions only.

Result: **1,972 tests, 10,528 assertions, 0 failures, exit 0**.

### P014A HTTP job

Disposable services: PostgreSQL 18 (`postgres:18`, database
`penpot_p014a_ci`, role `penpot_p014a`) and Valkey 9 logical DB 15. The
container network used the workflow service names `postgres` and `redis` and
the exact committed URI checks.

Result: **46 tests, 598 assertions, 0 failures, exit 0**.

The run covered governance-owner content access after direct-grant revocation,
promoted Organization Owner content access, readable library usage,
governance-versus-administration separation, Main Merge authority, and
negative unauthorized access.

### P0011B disposable job

Disposable services: PostgreSQL 18 (`postgres:18`, database
`penpot_p0011b_qa1`, role `penpot_p0011b`) and Valkey 9 logical DB 14, using
the exact workflow URI values and fail-closed target checks.

Result: **4 tests, 81 assertions, 0 failures, exit 0**.

The run covered governance Search visibility, revoked membership denial,
ordinary-member denial, cross-Organization isolation, direct-grant precedence,
and disposable target identity validation. The historical restore rehearsal was
not run.

## Media fixture

The two successful `media-object-from-url` tests no longer require an external
GitHub download. They mock `app.http.client/req-with-redirects` only inside the
test and load an original locally generated JPEG fixture:

- Path: `backend/test/backend_tests/test_files/anna-pelzer.jpg`
- Dimensions: 1024x683
- Size: 9466 bytes
- SHA-256: `f975365b9f0e4b127c64658ca0e21c06cb045a758df8e3982268962551f91088`

The image was generated locally with ImageMagick from a two-color gradient; it
was not copied from a third-party repository. The production media HTTP,
validation, SSRF, and storage code was unchanged. Existing connection-error,
timeout, status-code, and sanitization tests remain active.

Media result: **42 tests, 244 assertions, 0 failures, exit 0**.

## Static checks

- `cljfmt check src test`: passed, exit 0.
- `clj-kondo --parallel --lint ../common/src/ src/`: passed with zero errors and
  zero warnings, exit 0.
- `git diff --check`: passed.
- No migrations, workflow removals, credentials, or proxy configuration were
  added to the repository.

## Local commits

The two scoped commits were created and validated:

1. `7029433402f775e5852ea8471b605a3a87dc4756` — R38 HTTP contract alignment,
   including the HTTP test and R38/R38B/R38C reports.
2. `1993bae3436fba662a91f8117fb8eb7c1a9b345d` — R39 deterministic media
   tests, the generated fixture, and R39 evidence reports.

Both commits passed `./scripts/check-commit`. The untracked R33 report remains
excluded from both commits.

## Git and publication limits

`git merge-base --is-ancestor 439ee6220953035eefa44cecc4092b668778730f HEAD`
passed, and the outgoing diff passed `git diff --check`. A fresh
`git fetch origin development` remains blocked by `Recv failure: Connection
reset by peer`; the cached remote SHA `439ee6220953035eefa44cecc4092b668778730f`
is historical only. A human must perform a fresh remote and fast-forward audit
before any push.

R15 Main Merge authorization, R16 isolation guards, R24/R30 three-job topology,
and the approved product contract remain unchanged. Team-derived runtime remains
disabled. Nitrate licensing remains unresolved. Issue #150 remains
**PARTIAL / NO-GO**; Issue #151 was not started.
