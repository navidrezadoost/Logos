# LOGOS R38 — P014A HTTP Contract Alignment

**Status:** PARTIAL — dedicated P014A and P0011B validation now pass; critical
shared regression suites remain to be rerun.

**Local HEAD:** `70b8587d5f8b95e70292b431efaae931b5c9457e`

**Remote:** Fresh fetch was attempted but failed with `Recv failure: Connection
reset by peer`. Cached `origin/development` is not treated as fresh evidence.

## Failure classification

The previous P014A execution reached **46 tests and 598 assertions** and
reported six failures:

| Test | Classification | Evidence and correction |
| --- | --- | --- |
| `organization-library-relationship-metadata-requires-readable-files` | A | The project owner remains an active Organization governance reader after direct-grant revocation. Usage `1` is correct because the referencing file is readable. The assertion was updated from `0` to `1`. |
| `organization-membership-authorization` | A | The test promotes `member` to Organization Owner before checking project access. The prior not-found expectation contradicted the approved governance contract. It now expects HTTP 200 for project read; administration remains separately tested. |
| `owner-without-grant-is-denied` (four assertions) | A | The caller is the active Organization Owner. Removing `project_profile_rel` must not remove governance content access. The test was renamed and now checks HTTP 200 project/file reads and discovery. |

No production authorization defect was proven by these six failures. The R37
Search correction remains unchanged.

## Contract preserved

- Active Organization Owner/Admin receives content read/edit access for active
  Organization Projects without a direct Project row.
- Direct Project grants remain the first resolver source.
- Governance access does not set Project owner/admin flags.
- Main Merge still requires direct Project edit authority.
- Ordinary members, revoked members, cross-Organization profiles and deleted
  resources remain denied by their existing checks.
- Team-derived runtime access remains disabled.

## Local changes

Modified but not committed:

- `backend/test/backend_tests/rpc_organization_project_http_test.clj`
- `docs/reports/LOGOS_R38_P014A_HTTP_CONTRACT_ALIGNMENT.md`

The P014A test changes are limited to obsolete contract expectations. No
production source, workflow, migration or permission rule changed.

## Validation

- R37 P0011B: **4 tests / 81 assertions / 0 failures** on PostgreSQL 18.7 and
  Valkey DB 14.
- Previous P014A run: **46 tests / 598 assertions / 6 failures** before these
  expectation updates.
- Post-correction P014A run: **46 tests / 598 assertions / 0 failures / 0
  errors**, exit `0`, on PostgreSQL 18.7 and Valkey DB 15.
- Post-correction P0011B run: **4 tests / 81 assertions / 0 failures / 0
  errors**, exit `0`, on PostgreSQL 18.7 and Valkey DB 14.
- `cljfmt check`: pass.
- `git diff --check`: pass.
- Main Merge, Branch Review, CF6, native permissions/export and focused Search
  suites: not rerun in R38.

Because the required R35 regression set remains unverified, no commit was
created. The two dedicated suites are green; local commit still requires the
critical shared regressions and final outgoing diff checks.

Issue #150 remains PARTIAL / NO-GO. No push, deployment, Team-derived runtime
activation or Issue #151 work occurred. The untracked R33 report remains
untouched.
