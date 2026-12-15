# P0-013D Governance Hardening & End-to-End Acceptance

**Status: COMPLETE — ISOLATED ACCEPTANCE VERIFIED**

Base commit: `1b9fae7f49`

This work remained isolated. No Live database, feature flag, migration,
deployment, backup or remote was changed.

## Isolated PostgreSQL recovery

The prior `127.0.0.1:5544` service was unavailable because no prior Logos
PostgreSQL container existed in `docker ps -a`. No matching stopped container
or identified Logos data volume was available to restore. The existing Docker
volumes belonged to other Compose projects and were left untouched.

A new disposable PostgreSQL 18.6 container was created with the unique volume
`logos-p013d-r1-pgdata`, bound only to `127.0.0.1:5544`. A separate disposable
Valkey 8.1.10 container was bound only to `127.0.0.1:6388`. Tests and runtime
acceptance used only databases in this new container. The Live port 5433 was
not used.

The migration database began at the state immediately before 0159 (173 ledger
rows, latest migration 0158). The application migration runner applied 0159
through 0165 in order. Reapplying that migration subset through the native
framework did not add duplicate ledger entries. The final ledger has 180
rows, from `0001-add-extensions` through
`0165-add-logos-branch-review-merge`; migrations 0159–0165 each appear once.
The new database started without legacy Organization records. Existing native
standalone File behavior was exercised by isolated tests, but this run did not
measure migration against a populated legacy production-like dataset.

## Main protection and mutation paths

Main protection is derived from the persisted `logos_branch` Main marker and
File identity. It does not depend on Branch or Review feature flags, File
ownership, Project Owner/Admin status, or a client-supplied identifier. The
native File update boundary, File data replacement, lifecycle operations,
SREPL replacement and maintenance paths apply the scoped server-side guard.
Internal capabilities are dynamically scoped, operation-limited and bound to
the intended File.

The focused protection suite passed **15 tests, 47 assertions**. Coverage
includes `reset-file-data!` ordering before content replacement, direct
File-data writes, Owner/Admin attempts, flags off, standalone compatibility,
non-Main writes and capabilities against unrelated Files.

## Merge transaction and notifications

The approved Main merge suite passed **16 tests, 118 assertions**. Its fault
injection throws after File persistence but before transaction commit and
checks that Main content and revision, Review state, merge ledger and
checkpoints roll back. It also verifies that no success notification is
published and that the same Review can then merge successfully. The native
after-commit notification path is exercised for approved Main and non-Main
merges.

The real HTTP/RPC authorization suite passed **3 tests, 34 assertions**.
Direct native Main writes are rejected over HTTP while the approved Review
path remains usable.

## Browser acceptance

The isolated Browser suite passed **18 tests, 0 failures, 0 skips** in 55.1
seconds using two newly registered test users and normal signed sessions.
Chromium ran with its default sandbox; the test config no longer passes
`--no-sandbox`.

The two feature-off cases both ran. With Branches off, the Branch UI and Branch
working File were unavailable and a direct Main content write was denied. With
Reviews off, the review UI and approved-merge RPC were unavailable, direct
Main writes remained denied, and the still-valid approval succeeded after
switching back to the enabled runtime. Main content and revisions were checked
around denied attempts.

The first rerun found a temporary proxy error handler issue; a browser socket
reset had ended the proxy process. A later rerun initially used bare frontend
flag names, so Branch controls were absent. The temporary proxy was corrected
to use the required `enable-...` flag names and handle closed browser sockets.
The clean final run then passed all 18 tests. These fixes were limited to the
temporary test harness and Playwright launch configuration.

## Focused backend verification

Individually run suites passed:

| Suite | Tests | Assertions |
| --- | ---: | ---: |
| Main protection | 15 | 47 |
| Approved Main merge | 16 | 118 |
| Branch lifecycle and history | 55 | 359 |
| Branch Review lifecycle | 19 | 143 |
| Main merge HTTP/RPC | 3 | 34 |
| Native File | 50 | 490 |
| Snapshot | 2 | 33 |
| Repair | 14 | 96 |
| Binfile | 8 | 33 |
| Team | 61 | 385 |
| Object GC | 8 | 32 |
| Object deletion | 4 | 23 |

Total: **275 tests, 1,793 assertions, 0 failures** across the focused passing
suites. They were run individually because combined namespace execution
interferes with the test harness's database-reset fixtures.

The existing `rpc-project-test/test-deletion` failure (1 test, 13 assertions,
1 failure) and `rpc-management-test/clone-template` failure (1 test, 4
assertions, 2 failures) reproduce on detached base commit `1b9fae7f49` with the
same database setup. They are pre-existing baseline failures.

The Organization HTTP fixture was inspected but not executed: it hardcodes
database `penpot_p011b_r2`, Redis DB 9, port 34519, data directory
`/home/navidrezadoost/.local/state/logos-penpot-native/p0-010a-restore/pgdata`
and ledger 175. Running it would target a different, unverified database
identity. These stale fixture assumptions are not evidence of a current code
failure.

## Quality checks

- Frontend main compilation completed: 1,202 files processed, 0 warnings.
- Playwright JavaScript formatting passed for the changed test and auth files.
- SCSS lint and formatting checks passed.
- `git diff --check` passed.
- Clojure formatting passed for all changed Clojure source and test files via
  the repository's pinned cljfmt 0.15.5 dependency.
- `pnpm run lint:clj` could not run because `clj-kondo` is not installed
  (`clj-kondo: command not found`). Clojure lint is unverified.

## Remaining qualification limits

Release qualification still needs a populated legacy-data migration rehearsal
and an available `clj-kondo` run. The two baseline test failures and the stale
Organization HTTP fixture remain documented. No Live activation or deployment
is authorized by this isolated acceptance.

## Final isolated service state

The temporary backends and frontend proxies were stopped after acceptance.
The disposable PostgreSQL and Valkey containers remain available on loopback
ports 5544 and 6388; `pg_isready` and `valkey-cli ping` both succeeded at
closeout. No listener remained on Live port 5433.

## Commit

Implementation commit: `d08660edcfddaf64f2613502049536bf090893cb`.
The report is included in a documentation-only follow-up commit. No push was
performed.
