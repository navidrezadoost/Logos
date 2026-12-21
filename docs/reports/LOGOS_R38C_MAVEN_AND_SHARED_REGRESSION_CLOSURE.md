# LOGOS R38C — Maven and Shared Regression Closure

**Status:** PARTIAL — dependency recovery succeeded and focused suites passed,
but the complete shared Backend suite remains red.

**Local HEAD:** `70b8587d5f8b95e70292b431efaae931b5c9457e`

## Source consistency

The current P014A source is
`backend/test/backend_tests/rpc_organization_project_http_test.clj` with
SHA-256:

`70ada13fa7114cc7cf5160041cc7453ff7213ae70e7d2c8884f6ba6b85ac7967`

The working-tree diff contains the six approved contract corrections:

- governance Owner access remains available after direct Project grant removal;
- the test name now states that governance access is retained;
- Project and File reads and discovery expect HTTP 200 for the active Owner;
- readable library usage expects one readable referencing File;
- promoted Organization Owner content access expects HTTP 200 while grant
  administration remains separate.

The tested source is the same source proposed for the local commit. No
production authorization, workflow, migration or permission rule changed.

## Maven recovery

The initial failure was dependency resolution through `repo1.maven.org` from
an isolated container. Recovery used the trusted local HTTP proxy at
`http://127.0.0.1:8080`, a temporary Maven `settings.xml` proxy entry, and a
temporary Git config for the two declared Git dependencies (`funcool/yetti` and
`funcool/datoteka`). No repository or CI configuration was changed, and no
credentials were stored. The complete dependency graph resolved with exit `0`.

## Dedicated isolated suites

- P014A HTTP: **46 tests, 598 assertions, 0 failures, 0 errors**, exit `0`.
  PostgreSQL 18.7, database `penpot_p014a_ci`, role `penpot_p014a`, Valkey DB
  15, explicit identity and destructive-reset guards.
- P0011B: **4 tests, 81 assertions, 0 failures, 0 errors**, exit `0`.
  PostgreSQL 18.7, database `penpot_p0011b_qa1`, role `penpot_p0011b`, Valkey
  DB 14, explicit opt-in and identity guards.

## Shared security regressions

All focused suites passed against disposable PostgreSQL 17 and Valkey 9, DB 1:

| Suite | Result |
| --- | --- |
| Main Merge | 34 tests, 275 assertions, 0 failures |
| Branch Review | 43 tests, 300 assertions, 0 failures |
| Organization Project permissions | 10 tests, 51 assertions, 0 failures |
| CF6 serialization probe | 1 test, 9 assertions, 0 failures |
| Library export authorization | 8 tests, 39 assertions, 0 failures |
| Export integrity | 14 tests, 90 assertions, 0 failures |
| Export trust boundary | 13 tests, 85 assertions, 0 failures |
| Search focused | 3 tests, 6 assertions, 0 failures |

## Complete shared Backend suite

The normal suite was run with only the intentional P014A and P0011B skips and
with the existing P013C/P016/P017A HTTP disposable targets configured. It
finished with:

**1,972 tests, 10,527 assertions, 26 failures, exit `26`.**

The failures are confined to existing external-media and HTTP export paths:

- `rpc-binfile-export-http-test/debug-export-approved-admin-serves-trusted-archive`
  (4 failures);
- `rpc-media-test/media-object-from-url` (11 failures);
- `rpc-media-test/media-object-from-url-command` (11 failures).

The persisted stack evidence shows media connection/object retrieval failures;
these are not caused by the R38 HTTP contract diff. The complete suite is not
qualified for publication until these failures are independently classified or
resolved in an approved scope.

## Quality checks and commit decision

- `cljfmt check --parallel=true src/ test/`: exit `0`.
- `clj-kondo --parallel --lint ../common/src/ src/`: exit `0`, zero errors and
  warnings.
- `git diff --check`: exit `0`.
- Fresh `git fetch origin development`: still blocked by `Recv failure by peer`;
  cached remote state is not treated as fresh.

No commit was created because the complete shared Backend suite did not pass.
The R33 report remains untracked and untouched. Temporary disposable services
were used only for validation and are not part of the repository.

Issue #150 remains **PARTIAL / NO-GO**. No push, deployment, Team-derived
runtime activation or Issue #151 work occurred.
