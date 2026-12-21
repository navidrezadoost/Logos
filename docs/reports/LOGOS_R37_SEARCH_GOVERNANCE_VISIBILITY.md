# LOGOS R37 — Search Governance Visibility

**Status:** PARTIAL — correction locally validated; hosted validation remains
required.

**Branch:** `development`

**Local baseline:** `aafa757fa21a76fecb580222283da26a44e2506f`

**Remote evidence:** A fresh fetch was attempted and failed with `Recv failure:
Connection reset by peer`. The cached `origin/development` value remains
`439ee6220953035eefa44cecc4092b668778730f`; it is not fresh remote evidence.

## Finding

`app.rpc.commands.search/search-files` built its candidate `projects` CTE from
Team membership, direct Project rows and test-only Team grants. It did not add
an active Organization Owner or Admin who had no direct Project row. The later
bulk permission resolver could not return a row that the CTE had already
excluded. The final Organization predicate also allowed only a direct grant or
a Team grant.

The affected query is in
`backend/src/app/rpc/commands/search.clj:18-100`, and the parameter binding is
at lines 102-118.

## Correction

The query now has a fourth candidate branch at lines 54-63 for active
`organization-owner` and `organization-admin` membership. The final
Organization boundary at lines 83-99 applies the same governance check. This
keeps the order of sources in the resolver: direct Project access, active
Organization governance, then explicitly enabled Team grants. It does not set
Project owner or admin flags, and it does not change Main Merge rules.

## Regression coverage

`backend/test/backend_tests/rpc_organization_project_p0011b_disposable_test.clj:200-233`
adds `p0011b-search-includes-organization-governance-access`.

The test creates an Organization Admin with Team Viewer membership and no
direct Project row, checks Search for both the Owner and Admin, then removes
the Admin membership and checks that Search is empty. Existing P0011B negative
cases were adjusted so an Organization Owner is not treated as an unauthorized
profile under the approved governance contract.

The dedicated local run used PostgreSQL 18.7 and Valkey 9, with the disposable
P0011B identity and logical database 14:

```text
4 tests, 81 assertions, 0 failures, exit 0
```

Before the query correction, the new regression failed with an empty Search
result for the governance-only Owner path. After the correction it passed.

## HTTP validation

The full P014A HTTP namespace was also run with PostgreSQL 18 and Valkey DB 15
because Search is an HTTP-facing RPC. The namespace reached 46 tests and 598
assertions, but ended with 6 failures. The failures are existing contract
expectations that still deny Organization Owner/Admin governance access in
`rpc_organization_project_http_test.clj`, including
`owner-without-grant-is-denied` and the membership authorization case. They are
not connection or Search SQL failures. No HTTP test assertions were changed in
R37.

The hosted P014A job must therefore be rerun after the approved HTTP contract
tests are reconciled. R37 does not weaken guards or mark that job green.

## Quality checks

- `clj-kondo --parallel --lint ../common/src/ src/`: pass, 0 errors, 0 warnings.
- `cljfmt check` on the two changed Clojure files: pass after formatting.
- `git diff --check`: pass.
- P0011B disposable identity guard: pass on PostgreSQL 18.7 and Valkey 9.

No workflow, migration, Team-derived runtime gate, or production authorization
policy was changed. R15 Main Merge authorization, R16 isolation guards and the
R24/R30 three-job topology remain unchanged. Nitrate licensing remains
unresolved. Issue #150 remains PARTIAL / NO-GO and Issue #151 was not started.

## Files changed

- `backend/src/app/rpc/commands/search.clj`
- `backend/test/backend_tests/rpc_organization_project_p0011b_disposable_test.clj`
- `docs/security/LOGOS_R36_PROTECTED_ROUTE_MATRIX.md`
- `docs/reports/LOGOS_R37_SEARCH_GOVERNANCE_VISIBILITY.md`

No push, deployment or production activation was performed. A focused commit
and hosted rerun require normal review and the repository's publication gates.
