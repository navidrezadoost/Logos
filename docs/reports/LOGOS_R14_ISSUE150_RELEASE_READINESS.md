# LOGOS R14 — Issue #150 Release-Readiness and Acceptance Audit

**Date:** 2026-12-20  
**Branch:** `development`  
**Baseline:** R13 commit `0c3ff293cb42dc19d4700cdfc6b379f2767da6db`  
**Overall status:** **PARTIAL — not ready for production activation**

## Scope and evidence boundary

This audit evaluates the approved product contract, the implementation inventory, the
R13 reconciliation correction, and the tests already recorded in the repository. The
GitHub CLI request for Issue #150 was attempted but failed because the environment
could not reach `api.github.com`; the matrix below therefore uses the approved product
decisions and the Issue #150 acceptance criteria supplied for this audit.

The Team-derived Logos project-grant runtime gate remains disabled. Native Team
membership behavior is not evidence that explicit `logos_project_team_grant` behavior
is production-ready. Historical test counts in the inventory are cited as historical
evidence and were not re-run as a full R14 suite.

## Repository readiness

| Check | Result | Evidence |
|---|---|---|
| Active branch | PASS | `git branch --show-current` = `development` |
| Local HEAD | PASS | `0c3ff293cb42dc19d4700cdfc6b379f2767da6db` |
| Published `development` HEAD | PASS | `origin/development` matched local HEAD during preflight |
| Working tree before this report | PASS | clean |
| Approved product contract | PASS | `LOGOS_PRODUCT_DECISIONS_APPROVED.md` |
| Team-grant runtime | BLOCKED | test-only feature gate remains disabled |
| Nitrate licensed mutation path | BLOCKED | R11/R12 evidence recorded `licenses=false`; mutation returned HTTP 403 |

## Acceptance matrix

Status meanings: **PASS** means the criterion is supported by source and focused
evidence; **PARTIAL** means only a bounded path or historical evidence is covered;
**BLOCKED** means an external prerequisite prevents qualification; **FAIL** means the
current behavior conflicts with the approved contract.

| Criterion | Source symbol / path | Existing evidence | Direct vs Team; revocation and concurrency | Standalone | Status |
|---|---|---|---|---|---|
| Direct Project grant controls read/edit | `permissions/get-organization-project-permissions`, `get-file-read-permissions`, `get-file-content-permissions` | `rpc-organization-project-permissions-test` (10 tests, 47 assertions, R13); direct precedence role tests | Direct grant is proven. Team fallback is behind the test-only gate. Direct revocation is rechecked. | Native file permissions remain in use. | **PASS for direct / PARTIAL overall** |
| Team fallback requires active membership, scope, role, and lifecycle | `permissions/resolve-organization-team-grant`, `logos_project_roles/resolve-role` | Historical HTTP and role tests; R13 reconciliation tests cover active, revoked, deleted, inactive, missing, malformed, and Nitrate error states | Explicit Team grant behavior is not production-enabled. Team membership revocation evidence is not equivalent to explicit grant revocation. | No Organization grant path is used for standalone Projects. | **PARTIAL** |
| Deterministic role resolution and no capability union | `logos_project_roles/resolve-role`, `select-team-grant` | `direct-grant-takes-precedence-without-capability-union`; `team-role-selection-is-deterministic`; revocation and malformed-grant tests | Direct precedence is deterministic. The role hierarchy is a technical proposal, not a CTO-approved policy. | N/A | **PARTIAL for product acceptance** |
| Organization, Project, and Team lifecycle checks fail closed | `permissions/get-organization-project-permissions`; R13 reconciliation helper | Focused permission suite and R13 9-test/35-assertion reconciliation suite; isolated PostgreSQL migration 0170 path | Direct lifecycle checks are covered. Team/Nitrate distributed state remains bounded. | Standalone path is separate. | **PASS for tested paths / PARTIAL overall** |
| File read, edit, and mutation authorization | `files/has-edit-permissions?`, `check-edition-permissions!`, file mutation checks | Historical HTTP matrix; `team-grant-revocation-wins-before-a-parked-file-write`; membership revocation race | Direct and selected Team test paths recheck authority. Full Team route matrix is not qualified for activation. | Native standalone checks preserved. | **PARTIAL** |
| Project and file listings hide unauthorized content | `projects.clj` listing queries; `files.clj` listing adapters | Historical direct listing tests; inventory records Team-derived listing gaps | Project listing SQL does not fully integrate explicit Team grants. Revocation/hide coverage is incomplete. | Native standalone listings remain. | **PARTIAL** |
| Search respects authorization | `search.clj` | Historical direct and Team candidate omission/hide tests | Some Team paths are covered, but the complete explicit-grant route and revocation matrix is absent. | Native standalone search remains. | **PARTIAL** |
| Comments and unread counts respect authorization | `comments.clj` | Historical positive Team thread/unread evidence and direct tests | Read coverage is stronger than write coverage; explicit Team grant revocation coverage is incomplete. | Native behavior remains. | **PARTIAL** |
| Linked libraries and relationship metadata require readable files | `files.clj`, library relationship handlers, HTTP route tests | `linked-library-discovery-hides-unreadable-files-and-references`; `organization-library-relationship-metadata-requires-readable-files` | Direct HTTP behavior is evidenced. Cross-Project Team-grant and revoke-race coverage remains incomplete. | Standalone library behavior preserved. | **PARTIAL** |
| Binary export never emits an incomplete archive | `binfile.clj`, `http/assets.clj` | `include-libraries-denied-over-http`; `export-include-libraries-denies-unreadable-linked-library`; trust-boundary tests deny before writing entries | Direct grant revocation is tested. Explicit Team-grant export is not qualified. Required linked-library denial must fail the export, not return a valid-looking partial archive. | Native export remains. | **PARTIAL** |
| Assets, previews, thumbnails, fonts | `http/assets.clj`, `permissions/has-team-asset-read-permissions?` | Direct stream recheck tests; historical font Team route tests | Direct asset rechecks are covered. Complete explicit Team grant and revocation race matrix is absent. | Native asset access remains. | **PARTIAL** |
| WebSocket subscription and delivery revocation | `http/websocket.clj`, file subscription checks | Unit tests: `queued-file-event-is-dropped-after-access-revocation`, `queued-team-event-is-dropped-after-membership-revocation`, subscription permission tests; historical organization HTTP revocation test | Native Team and direct paths are evidenced. A full live explicit Team-grant session/delivery matrix is unverified. | Native subscriptions remain. | **PARTIAL** |
| Branch, Design Review, Handoff, and Merge gates | `logos_branch_reviews.clj`: `can-execute?`, `check-edit!`, `merge-approved-review` | Main-merge tests cover reviewer revocation, executor revocation, stale approval, handoff, lock serialization, and CF3 direct grant races | The workflow and direct grant races are strong. Handoff grants no Merge right. However, Merge currently checks content-edit authority; if Team grants are enabled, an edit-capable Team role could reach this gate without a separate Merge capability. | Standalone workflow remains native. | **PARTIAL; policy/security decision required** |
| Main direct-edit bypass and activity provenance | Main mutation commands and audit hooks | Approved contract and existing Main/merge activity tests | Direct Main editing bypasses review/handoff as approved, while activity remains recorded. Broad Team route provenance is not fully audited. | Preserved. | **PASS for approved direct behavior / PARTIAL overall** |
| Team grant creation, update, scope, and revocation | Organization Project grant RPC/HTTP handlers | Historical HTTP grant delegation and revocation tests | Route behavior exists in tests, but runtime activation and distributed revocation qualification remain open. | N/A | **PARTIAL** |
| Merge vs explicit Team-grant revocation under concurrency | `merge-approved-review`, project lock, grant writer paths | CF3 proves direct Project grant revocation; CF7 proves native Team membership serialization | No dedicated explicit `logos_project_team_grant` revoke-vs-Merge proof. Current Team runtime is disabled. | N/A | **BLOCKED** |
| Nitrate Team move/detach and cross-store recovery | `app.nitrate/call`, R12 reconciliation helper | R10/R11 Admin Console identity/connectivity reads; R13 typed read-only reconciliation tests | No valid activation code, positive licensed mutation, timeout/unknown outcome, retry/idempotency, or cross-store atomicity evidence. | N/A | **BLOCKED** |
| Standalone Project compatibility | Native permission branches in `permissions.clj`; standalone tests | Existing standalone permission and workflow coverage | Logos grant resolver is only consulted for Organization Projects; no Team grant should alter standalone behavior. | Native path is preserved. | **PASS** |

## Merge applicability decision

Under the approved product contract, a Team role does not itself grant Merge or Main
edit authority. The current Merge implementation calls `files/has-edit-permissions?`
before and after the Project lock. That is correct for direct Project grants, but it is
not a separate Merge capability check. If the Team-grant gate is enabled while the
current role capabilities remain unchanged, a Team UX/UI Designer or Developer with
content-edit capability could satisfy the executor edit check. This is a policy and
security gap, even though the production gate is currently disabled.

Therefore, “Team-grant revocation versus Merge” is **applicable if Team-derived
execution is enabled** and is **blocked today**. It must not be marked passed by the
existing CF3 direct-grant tests. Before activation, the CTO must choose one of these
explicit policies:

1. keep Merge restricted to a separate explicit Project capability and make the Merge
   check require that capability; or
2. approve a Team-derived Merge capability, define its role assignment and revocation
   semantics, then add dedicated authorization and lock-race tests.

## Role-policy decision record for CTO review

### Current implementation proposal

- Direct Project grant wins over Team grants.
- Team grants do not union capabilities.
- Among active Team grants, the proposed order is `Head of Design` > `UX/UI
  Designer` > `Developer` > `UX Researcher` > `Project Viewer`.
- Equal roles use a deterministic Team ID tie-break.
- `PRODUCT_DESIGNER` is removed; `UX_UI_DESIGNER` remains; `UX_RESEARCHER` remains
  in the first version.

### Surprising outcome

A user with a UX/UI Designer Team grant can have edit capability reduced to read-only
when a higher-priority Head of Design Team grant is added. This follows the fixed
priority and no-union rules, but it is not capability-monotonic and can surprise users.

### Options

| Option | Benefit | Cost / risk |
|---|---|---|
| Keep fixed priority | Simple and deterministic | Higher-priority read-only roles can remove edit access |
| Enforce one active Team role per user and Project | Removes ambiguity and downgrade surprises | Requires validation, migration, and owner-facing controls |
| Let the Project Owner select the effective role | Explicit and auditable | Adds policy and UI complexity |
| Rank by needed capability | Preserves edit in more cases | Can defeat governance intent and role meaning |
| Add a separate explicit Merge capability | Aligns Merge with the approved contract | Requires resolver, policy, migration, and concurrency tests |

No option is approved by this audit. The decision changes `logos_project_roles.clj`,
its unit matrix, permission/HTTP tests, and possibly schema constraints and owner UI.

## Nitrate blocker and operator checklist

The reconciliation helper is intentionally read-only and has typed failures. It does
not create, move, or detach Teams. Nitrate mutation qualification remains blocked by
the licensing prerequisite.

Before production activation, the operator must:

- obtain an official isolated activation code through the supported license manager;
- run the disposable Admin Console with the supported image, migrations, network, and
  process-scoped shared key;
- verify `/api/connectivity` reports licenses as enabled, then verify identity and
  Team/Organization reads;
- run positive and negative Team move/detach tests, including timeout, unknown
  outcome, retry, idempotency, and cross-store failure recovery;
- capture local and remote state for each mutation and tear down the disposable
  environment;
- rerun the full explicit Team-grant route matrix, including revocation races and
  WebSocket delivery;
- resolve the role hierarchy and separate Merge authority decisions.

No activation code, token, or credential belongs in this report.

## Diagnostic boundary audit

`logos_team_scope_reconciliation` is an internal backend helper. It has no public RPC
or HTTP registration and is not part of the public `app.rpc` method surface. It reads
active grants with deterministic ordering and bounded pagination, batches the Nitrate
read, returns typed `:ok`/`:error` results, treats missing or inactive references as
unknown or explicit errors, and does not mutate local or remote state. R13 evidence
covers nine focused tests with 35 assertions, including a real PostgreSQL path with
migration 0170.

This boundary is suitable for diagnostics. It is not evidence that Nitrate mutations,
Team-derived runtime authorization, or release readiness are complete.

## Release decision

**Issue #150 remains PARTIAL. Do not enable Team-derived runtime access and do not
start Issue #151.** The direct Project authorization and workflow foundations are
substantially implemented, but production activation requires the Nitrate licensing
path, a final role policy, a separate Merge authority decision, and the missing
explicit Team-grant route and concurrency evidence.
