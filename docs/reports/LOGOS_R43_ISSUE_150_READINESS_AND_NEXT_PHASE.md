# LOGOS R43 — Issue #150 Readiness and Next Phase

**Published SHA:** `01509b333175b00b941a61abe7e55ea21baf1f72`
**Hosted run:** [50850170317 Attempt 2](https://github.com/navidrezadoost/Logos/actions/runs/50850170317/attempts/2)

## Executive assessment

**Backend Hosted CI: PASS.** The published SHA passed Backend Tests, P0011B
Disposable Authorization, and P014A Isolated HTTP. Formatting, linting and the
actual test commands succeeded in all three jobs.

**Issue #150 Product Release: PARTIAL / NO-GO.** The code and tests establish a
strong direct-grant and Organization-governance baseline. Team-derived runtime,
live Nitrate behavior, several protected-route matrices and repository
protection enforcement remain unresolved or unverified.

## Confirmed completed work

- Direct Project grants take precedence over governance and gated Team sources.
- Organization Owner/Admin content visibility is separated from Project
  administration and Main Merge authority.
- Ordinary members, revoked grants, cross-Organization callers and deleted
  resources fail closed in the covered paths.
- Search governance visibility, Branch Review, Main Merge, linked-library export
  integrity and deterministic media tests passed in the recorded suites.
- R16 disposable PostgreSQL and Valkey identity guards remain active.
- The hosted three-job Backend run passed on the exact published SHA.

## Outstanding blockers

1. Team-derived runtime is test-only and not approved for production.
2. Live Nitrate licensing, Team move/detach behavior and cross-store failure
   handling are not proven.
3. Route-specific coverage remains partial for linked-library discovery,
   WebSocket active-session revocation, Team-derived asset/font paths, comments,
   signed URL expiry and Team-grant revocation races.
4. Development branch protection and required status checks are not verified.
5. Product decisions for multi-Team precedence and role hierarchy remain open.

## Repository protection assessment

The GitHub API returned `404 Branch not protected` for the classic protection
endpoint and an empty ruleset list for the repository. This does not prove that
no organization-level rule, inherited ruleset, or administrator policy applies.
Required checks for the three Backend jobs are therefore:

**NOT VERIFIED — HUMAN ADMIN INSPECTION REQUIRED**

A repository administrator must inspect the effective rules for `development`
and record whether all three Backend jobs are required before merge or release.
No settings were changed during R43.

## Prioritized next engineering phase

### 1. R44 — Qualify Team/Nitrate authorization before runtime enablement

**Problem:** The resolver has test-only Team grant paths, but live Nitrate scope,
licensed service behavior, multi-Team precedence and grant-revocation-versus-
Merge races are not proven.

**Scope:** Obtain a CTO/legal decision on the license route; provision an
isolated licensed Nitrate test service if approved; add read-only scope checks,
revocation and move/detach failure tests; keep runtime disabled until all
negative cases pass.

**Regression tests:** Team scope match/mismatch, inactive external Organization,
Nitrate timeout/error, local commit failure after external success, grant revoke
versus Merge, and deterministic multi-Team precedence only after product
approval.

**Security invariants:** Fail closed on unknown external state; no stale Team
grant may authorize content; direct Project grants retain precedence; no
production activation.

**Exit criteria:** CTO/legal approval, isolated live evidence, zero unauthorized
access in the negative matrix, documented rollback, and explicit approval to
remove the runtime gate.

### 2. R45 — Close the protected-route authorization matrix

**Problem:** Several route families have source-level checks and nearby tests,
but no complete end-to-end matrix for Organization governance, direct Viewer
restriction, linked libraries, comments, assets, WebSockets and signed URLs.

**Scope:** Add focused disposable HTTP cases for each missing route and for
revocation between authorization and delivery. Keep native standalone routes on
native checks and reuse the central Logos resolver for Organization Projects.

**Regression tests:** Positive governance read, direct Viewer read-only, removed
grant denial, cross-Organization denial, inaccessible linked-library export,
comment metadata denial, asset/thumbnail denial, and active WebSocket revocation.

**Security invariants:** Same not-found behavior for missing and unauthorized
resources where required; no route may infer Project administration from
Organization governance; destructive fixtures remain fail closed.

**Exit criteria:** Every route in the matrix has a named test, hosted execution,
negative coverage and a recorded status of VERIFIED or an explicit approved
exception.

### 3. R46 — Verify development branch protection and release governance

**Problem:** The workflow passed, but effective required-status enforcement for
`development` is unknown.

**Scope:** Human administrator inspection of repository and organization rules;
record required jobs, bypass actors, draft behavior and merge restrictions.
Change settings only under separate owner authorization.

**Regression tests:** A governance rehearsal that confirms a failed Backend job
blocks the intended merge path, without changing production or weakening CI.

**Security invariants:** No bypass for failed required security tests; no agent
push; no force-push; no hidden required check.

**Exit criteria:** The effective rules are documented and all three Backend jobs
are required, or the owner records an explicit accepted exception.

## Risks and rollback

Do not enable Team-derived runtime, alter Nitrate integration, or widen route
permissions from this report. Any future code change must be a small corrective
commit with focused tests and a rollback path. If a new route test exposes a
permission regression, keep the fail-closed behavior and revert only the new
change after evidence review.

## Human decisions required

- Approve or reject the licensed Nitrate test path.
- Decide multi-Team role precedence and whether Team grants can ever authorize
  Main Merge or direct Main editing.
- Decide the accepted coverage threshold for WebSocket, signed URL and linked
  library revocation behavior.
- Confirm required status checks for `development`.
- Keep Issue #150 `PARTIAL / NO-GO` until these decisions and evidence exist.

No push, deployment, workflow change, production activation, Team-derived
runtime enablement or Issue #151 work occurred during R43.
