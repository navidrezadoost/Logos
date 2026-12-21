# LOGOS R43 — Issue #150 Authorization Readiness Matrix

**Branch:** `development`
**Published SHA:** `01509b333175b00b941a61abe7e55ea21baf1f72`
**Hosted evidence:** Backend workflow run `50850170317`, Attempt 2

Status values use the R43 definitions: `VERIFIED`, `PARTIALLY VERIFIED`,
`UNVERIFIED`, `BLOCKED`, and `NOT APPROVED`.

| Capability or route | Expected source | Implemented policy and tests | Local evidence | Hosted evidence | Status | Security impact / blocker |
| --- | --- | --- | --- | --- | --- | --- |
| Organization Owner/Admin content access | Active governance membership in the same Organization | Shared resolver grants read visibility without Project admin flags; HTTP cases cover promoted Owner/Admin and revocation | P014A and permissions suites passed | P014A passed | VERIFIED | Does not grant Main Merge or Project administration |
| Direct Project role precedence | Direct `project_profile_rel` grant before other sources | Direct grant wins; Team fallback is gated and disabled by default | R35/R38 suites passed | Shared, P0011B and P014A passed | VERIFIED | Prevents a weaker or stale source from widening access |
| Direct Project Viewer restriction | Direct Viewer remains read-only even for governance users | Read role shaping is covered, but the full combined governance-plus-Viewer matrix is not explicit in every route | Focused role tests passed; route matrix incomplete | No separate hosted count for every route | PARTIALLY VERIFIED | Must prevent governance from becoming edit/Main authority |
| Ordinary Organization member denial | No Project access without a grant | Resolver and HTTP denial cases fail closed | P0011B and HTTP suites passed | P0011B/P014A passed | VERIFIED | Protects default-deny Organization boundary |
| Revoked membership and removed grant | Re-read current membership/grant state | Revocation cases deny content and discovery | R38/P0011B suites passed | P0011B/P014A passed | VERIFIED | Prevents stale authorization after revocation |
| Cross-Organization isolation | Same Organization scope only | Scope checks reject foreign profiles and Teams | Isolated and HTTP tests passed | P0011B/P014A passed | VERIFIED | Prevents cross-tenant disclosure |
| Deleted Project/file handling | Deleted resources unavailable to ordinary reads | SQL lifecycle filters and HTTP not-found behavior are present | R31/R38 tests passed | Shared/P014A passed | VERIFIED | Prevents deleted-content enumeration |
| Search visibility and authorization | Candidate visibility followed by effective Project read check | Governance candidates are added, then filtered by the shared resolver | P0011B governance search passed | P0011B passed | VERIFIED | Search cannot disclose inaccessible files |
| Library usage and linked files | Caller must read source and every linked library | Export integrity is fail-closed; linked-library route coverage is incomplete | Export and P014A library cases passed | P014A passed | PARTIALLY VERIFIED | Cross-Project linked-library and Team-grant matrices remain open |
| Main Merge authority | Direct Project edit authority | Merge checks direct Project authority and preserves lock/recheck behavior | R35 and CF3 suites passed | Shared suite passed | VERIFIED | Governance and Team membership alone do not authorize Merge |
| Branch Review authority | Project-scoped review authority and fresh branch state | Review creation, assignment, approval and stale-generation checks exist | Branch Review HTTP suite passed | Shared suite passed | VERIFIED | Role eligibility remains separate from future product role taxonomy |
| Native standalone Penpot authorization | Existing native Penpot permission helpers | Standalone paths retain native checks | Compatibility and native suites passed | Shared suite passed | VERIFIED | Logos policy must not widen native standalone behavior |
| Team-derived runtime | Explicit approved Team grant policy and live scope validation | Test-only gate remains disabled; no production enablement | P0011B tests exercise isolated paths only | Jobs passed with gate disabled | NOT APPROVED | Multi-Team precedence and live Nitrate behavior are unresolved |
| R16 destructive DB and Valkey isolation | Explicit disposable identity and logical DB checks | Fail-closed guards protect destructive fixtures | R16/R23–R30 evidence passed | Dedicated jobs passed | VERIFIED | Required before any destructive test execution |
| Governance versus Project administration | Governance read visibility is separate from Project owner/admin flags | Resolver keeps `is-owner`/`is-admin` false for governance-only access | R35/R38 evidence passed | P014A passed | VERIFIED | Prevents privilege escalation |
| WebSocket active-session revocation | Recheck authorization at delivery or subscription boundary | Connection checks exist; immediate revocation of an open session is not proven | Source and existing tests only | No dedicated hosted case | PARTIALLY VERIFIED | Potential stale-session exposure |
| Protected asset/thumbnail/font routes | File or scoped Team authorization at request and stream boundaries | Direct paths covered; full Team-derived route matrix is absent | R36/R38 evidence | Shared/P014A related cases passed | PARTIALLY VERIFIED | Signed URL expiry and Team revoke races remain open |
| Comments and unread counts | Current File/Project read/comment permission | Central checks exist; complete governance and Team matrix is not run | Focused suites passed | Shared suite passed | PARTIALLY VERIFIED | Route-specific gaps could leak metadata |
| Nitrate Team move/detach and grant revocation races | Current external scope plus local grant state | Read-only reconciliation exists; live licensed integration and distributed atomicity are absent | R12/R13 source and unit evidence | No live Nitrate job | BLOCKED | Requires license, service, and controlled failure tests |

## Release interpretation

Hosted Backend CI is green for the published commit. Issue #150 is not green as
a product release: Team-derived runtime is not approved, Nitrate evidence is
blocked, and several route-specific race or delivery cases remain only partly
verified. No row above authorizes enabling Team grants or changing the approved
role hierarchy.
