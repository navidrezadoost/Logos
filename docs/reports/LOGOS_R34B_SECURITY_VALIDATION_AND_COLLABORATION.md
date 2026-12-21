# LOGOS R34B — Security Validation and Collaboration Expansion

**Issue:** #150
**Branch:** `development`
**Status:** PARTIAL — focused authorization validation passed; broader regression
and hosted evidence remain incomplete.

## Scope and baseline

- R34 starting/validated commit: `499dc3e4bb9a53ef5082b800b21f4995c9f747e9`.
- Fresh remote observed during validation: `439ee6220953035eefa44cecc4092b668778730f`.
- The remote baseline is an ancestor of the local R34 commit.
- No push, deployment, production activation, or Team runtime activation was
  performed.
- The pre-existing untracked R33 report was left untouched and unstaged.

## Approved product contract

`LOGOS_PRODUCT_DECISIONS_APPROVED.md`, section 3.3, gives active Organization
Owners and Admins full content access to Projects in their Organization. R34
implements that contract through the active `logos_organization_member` role.
The resolver grants content read/edit capability while leaving Project
`is-owner` and `is-admin` false. This preserves the separate governance rule
for Main Merge and Project administration.

The approved contract still requires direct Project roles to take precedence,
selects one effective role rather than unioning capabilities, and leaves the
Team role hierarchy unresolved. R34 does not treat the current Team order as a
product decision. Team-derived runtime access remains disabled.

## Implemented files and behavior

R34 changed the following tracked files:

- `backend/src/app/rpc/permissions.clj`
- `backend/src/app/rpc/logos_project_roles.clj`
- `backend/test/backend_tests/rpc_logos_project_roles_test.clj`
- `backend/test/backend_tests/rpc_organization_project_permissions_test.clj`
- `docs/architecture/LOGOS_R34_ROLE_HIERARCHY_DECISION_MATRIX.md`
- `docs/reports/LOGOS_R34_PRODUCT_AUTHORIZATION_HARDENING.md`

The role resolver now normalizes string role values, ignores malformed and
unsupported values, keeps stable one-role selection, and preserves the existing
source marker. No permission fields, authorization predicates, Main Merge
rules, migrations, feature flags, or CI workflow were changed.

The current working tree also contains the formatter-required indentation fix
in `backend/src/app/rpc/permissions.clj`. It is a separate local change and
must be committed without amending R34 if this work is accepted.

## Focused evidence

Executed inside `penpotapp/devenv:latest` with disposable PostgreSQL 17 and
Valkey 9 services. Environment included explicit disposable authorization,
`PENPOT_FLAGS=enable-backend-asserts`, the exact disposable database URI, and
Valkey logical database 1.

- `backend-tests.rpc-logos-project-roles-test`: 10 tests, 40 assertions,
  0 failures, 0 errors.
- `backend-tests.rpc-organization-project-permissions-test`: 10 tests,
  51 assertions, 0 failures, 0 errors.
- Combined focused run: 20 tests, 91 assertions, 0 failures, 0 errors.
- Container `cljfmt check --parallel=true src/ test/`: passed.
- Container `clj-kondo --parallel --lint ../common/src src/`: passed with
  0 errors and 0 warnings using a writable temporary cache copy.
- `git diff --check`: passed.

These results validate the changed organization permission and role-resolution
paths. They do not establish that the full Backend suite is green.

## Broader regression evidence and limits

A fresh disposable PostgreSQL database was used for
`backend-tests.rpc-logos-main-merge-test`. The result was **34 tests, 272
assertions, 175 failures and 1 error**. The first failures occurred before
merge execution: the approval fixture returned no approved review, followed by
parameter validation with nil `review-id` and `generation`. This points to a
fixture, migration, feature initialization, or environment mismatch in this
local execution. It is not evidence that R34 changed Main Merge behavior, and
it is not a passing result.

A broad mixed namespace run also included the HTTP guard namespace without its
required isolated opt-in and produced the expected fail-closed guard error.
The HTTP suite therefore remains a dedicated PostgreSQL 18/isolated-service
validation requirement. A separate Branch Review run produced baseline
failures and one error in the local environment; those failures were not
causally tied to the R34 diff and require independent triage.

Not completed in R34B:

- Full shared Backend suite.
- Dedicated P0011B and P014A hosted jobs.
- PostgreSQL 18 HTTP execution.
- Nitrate licensed move/detach qualification.
- External GitHub hosted CI rerun for R34.

## Authorization matrix status

| Area | R34B status | Evidence |
| --- | --- | --- |
| Organization Owner/Admin content read/edit | Validated | 10 permission tests; product contract section 3.3 |
| Direct Project role precedence | Preserved | Resolver path and existing tests; no policy change |
| Project owner/admin versus governance role | Preserved | Governance role does not set Project owner/admin flags |
| Main Merge authorization | Preserved by code scope | No Main Merge production code changed; local suite not green |
| Team membership alone | Preserved denied by default | Team runtime gate remains disabled |
| Malformed/unsupported roles | Validated | Role resolver tests pass |
| Team role precedence | Open product decision | Decision matrix remains explicitly unapproved |
| Protected route/export matrix | Incomplete | Requires full and hosted validation |
| Grant revocation and Nitrate outcomes | Open | Requires dedicated qualification |

## Collaboration and provenance boundary

R34 keeps effective-role provenance internal to the resolver. It does not add a
public API, cross-Project listing, or cross-Organization disclosure path. Any
future admin view must define the caller scope, returned grant source, revoked
state, and audit record before implementation. That design needs Product Owner
and security approval.

## Required next actions

1. Reproduce the Main Merge and Branch Review setup failures with the exact
   CI fixture and migration sequence before changing production code.
2. Run the focused protected-route matrix in isolated disposable databases,
   one namespace at a time.
3. Run P014A only in its PostgreSQL 18 dedicated job and preserve its identity
   and destructive-operation guards.
4. Obtain hosted CI evidence for R34 and compare counts with local results.
5. Decide the Team role hierarchy and provenance API before enabling any
   Team-derived runtime path.
6. Qualify Nitrate move/detach and uncertain-outcome recovery with a licensed
   isolated service.

## Final classification

**PARTIAL.** The R34 authorization change is implemented and its focused
organization and role tests pass. Broader local regression is not green, and
hosted CI, Nitrate, Team hierarchy, and provenance decisions remain open.

Security and governance confirmations:

- R15 Main Merge authorization was not changed.
- R16 disposable database and Valkey guards remain unchanged.
- R24/R30 three-job topology remains unchanged.
- Team-derived runtime remains disabled.
- Nitrate licensing remains unresolved.
- Issue #150 remains PARTIAL / NO-GO.
- Issue #151 was not started.
