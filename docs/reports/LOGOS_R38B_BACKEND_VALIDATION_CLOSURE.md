# LOGOS R38B — Backend Validation Closure

**Status:** PARTIAL

Local HEAD remains `70b8587d5f8b95e70292b431efaae931b5c9457e`. No R38B commit
was created because the required shared security regression set was not rerun.

## Dedicated validation

The corrected HTTP contract tests passed in the isolated PostgreSQL 18.7 and
Valkey 9 environment:

- P014A HTTP: **46 tests, 598 assertions, 0 failures, 0 errors**, exit `0`.
- P0011B disposable authorization: **4 tests, 81 assertions, 0 failures,
  0 errors**, exit `0`.

P014A used database `penpot_p014a_ci`, role `penpot_p014a`, and Valkey logical
DB 15. P0011B used `penpot_p0011b_qa1`, role `penpot_p0011b`, and Valkey
logical DB 14. Both retained explicit opt-in and destructive-reset guards.

## Contract evidence

The six former P014A failures were obsolete expectations. The updated tests
now cover governance-only Owner access, post-promotion Owner access, readable
library usage, and direct-grant revocation while retaining administration and
negative authorization checks.

R37 Search remains green at **4 tests / 81 assertions** and continues to deny
removed governance membership.

## Checks not completed

The following R35 comparison suites were not rerun in this closure:

- Main Merge (historical 34/275).
- Branch Review (43/302).
- Role and Organization permissions (20/91).
- CF6 serialization probe (1/9).
- Native permissions/export (8/39).
- Search focused suite (3/6).

The full shared Backend suite was not attempted. Fresh remote fetch still
fails with `Recv failure by peer`; cached remote state is unverified.

`cljfmt check` and `git diff --check` pass. No workflow, production source,
runtime Team gate, migration or Nitrate configuration changed. The untracked
R33 report remains untouched.

## Release decision

**PARTIAL — not ready for pre-push audit.** The dedicated P014A and P0011B
jobs are locally green, but shared security regressions, full shared Backend
results, commit validation and fresh remote ancestry remain outstanding.

Issue #150 remains PARTIAL / NO-GO. No push, deployment or Issue #151 work was
performed.

## Additional R38B checks

Backend `clj-kondo` completed with exit `0` and reported zero errors and
warnings. `git diff --check` completed with exit `0`.

A focused Main Merge run was attempted against disposable database
`penpot_ci_qa1` and Valkey logical DB 1, but the environment could not build
the Clojure classpath: Maven access to `repo1.maven.org` was refused from the
execution environment. Therefore no result is claimed for that suite or the
other R35 comparison suites. The failure is infrastructure-related and does
not establish a test failure.

A fresh `git fetch origin development` was also attempted and failed with
`Recv failure by peer`; no cached remote reference is treated as fresh
verification.
