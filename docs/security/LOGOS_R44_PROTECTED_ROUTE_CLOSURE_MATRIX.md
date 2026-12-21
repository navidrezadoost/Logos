# LOGOS R44 — Protected Route Closure Matrix

**Branch:** `development`
**Baseline:** `01509b333175b00b941a61abe7e55ea21baf1f72`
**Published hosted baseline:** `01509b333175b00b941a61abe7e55ea21baf1f72`
**Hosted evidence:** Run `50850170317`, Attempt 2

This matrix records source and test evidence. A passing related route does not
prove an untested route.

| Route or handler | Expected authorization source | Positive test | Negative/revocation test | Direct Viewer and governance behavior | Status | Remaining risk |
| --- | --- | --- | --- | --- | --- | --- |
| `projects/get-project`, project listings | Direct Project grant, or approved active Organization governance read | `organization-and-project-happy-path`; `owner-without-direct-grant-keeps-governance-access`; `organization-governance-and-direct-viewer-precedence` | `discovery-and-reads-respect-explicit-grant`; `organization-project-viewer-discovery`; revoked grant cases | Direct Project Viewer precedence keeps the grant read-only; removing it restores governance-only access. Main Merge still requires direct edit authority | VERIFIED | Team-derived precedence remains unapproved |
| `files/get-file`, file discovery/search | Central Project/file resolver | `discovery-and-reads-respect-explicit-grant`; hosted shared suite | Team-only denial, removed grant denial, deleted Project denial | Direct Viewer remains read-only; governance-only access follows the existing content policy | VERIFIED | Route-specific Viewer edit matrix should remain explicit |
| Project management and grant RPCs | Direct Project admin/owner authority | `organization-project-grants-are-admin-only`; `organization-project-grant-delegation` | Viewer and Team-only users receive not-found; revocation tests | Governance visibility does not grant grant-management rights | VERIFIED | No remaining defect shown |
| `create-file` and file mutations | Direct Project edit authority | Owner/editor mutation paths; `organization-governance-and-direct-viewer-precedence` | `organization-project-viewer-discovery` denies Viewer `create-file`; revoked grants deny writes | Direct Viewer remains read-only; governance-only content access is restored after removal | VERIFIED | More mutation endpoints can be added to the Viewer table |
| Main Merge | Direct Project edit authority | R35 Main Merge suite; hosted shared suite | Negative governance/Team cases and revocation tests; `organization-governance-and-direct-viewer-precedence` | Governance content access does not turn a direct Viewer row into Main Merge authority | VERIFIED | Hosted rerun is required for this local change |
| Branch Review | Project-scoped review authority and current Branch state | `rpc_logos_branch_reviews_http_test.clj`: `review-approval-over-http`, `review-authorization-over-http` | Unrelated user denial, missing reviewer, stale generation | Reviewer authority is separate from governance read | VERIFIED | UX/UI role eligibility remains a product decision |
| `export-binfile` with linked libraries | Read access to root and every linked library | `export-include-libraries-denies-unreadable-linked-library`; `linked-library-discovery-hides-unreadable-files-and-references` | Inaccessible, deleted and cross-Organization linked libraries are hidden or deny the full export | Viewer may export only when route policy grants read/export | VERIFIED | Team-grant export is not production-approved |
| Library relationship metadata | Read access to each visible File/library edge | `organization-library-relationship-metadata-requires-readable-files` | Inaccessible, deleted, revoked and cross-Organization references are filtered | Governance path uses the same resolver | VERIFIED | No confirmed disclosure defect in covered routes |
| Comments and unread metadata | File read/comment permission and share scope | `rpc_comment_test.clj`: `comment-and-threads-crud`; `mark-all-threads-as-read-requires-access-to-the-threads`; `organization-project-comment-http-authorization-matrix` | Revoked direct grant, cross-Organization profile and soft-deleted Project deny read, metadata and mutation routes | Owner, Editor and Viewer can use the same comment read/mutation policy while access is active | VERIFIED | Hosted rerun is required for this local change |
| Asset object and media routes | File-scoped read permission at request/stream boundary | `storage-media-and-thumbnail-boundaries`; thumbnail and preview tests | Cross-Organization, deleted, revoked and forged association cases | Governance read follows File permission; no admin widening | VERIFIED | Signed URL expiry after revocation remains outside proven scope |
| Thumbnails and link previews | File-scoped authorization and page scope | `organization-thumbnail-http-authorization-is-file-scoped`; `organization-file-link-preview-hides-private-metadata` | Forged thumbnail, private preview and restricted page denial | Viewer behavior is covered only for file-scoped reads | VERIFIED | Signed URL lifecycle remains a separate architecture question |
| Fonts | Native Team font scope or approved Project path | `font-listing-download-and-provenance`; `organization-project-team-grant-controls-font-routes` | Grant revoke, membership revoke and cross-scope denial | Team-derived Project runtime remains test-only | PARTIALLY VERIFIED | Production Team runtime is not approved |
| WebSocket subscription and delivery | Session validity plus current File/Team read permission | `websocket-subscription-and-revocation`; `websocket-session-revocation-stops-file-delivery` | Queued event, session, membership and grant revocation tests | Current delivery rechecks access and closes invalid sessions | VERIFIED | Immediate behavior is tested; broader concurrency remains limited |
| Signed resource URL expiry | Existing object-store expiry semantics | Existing asset tests check issuance and access | No test proves an issued URL is revoked before expiry | No new semantics approved | UNVERIFIED | Do not claim immediate revocation without product decision |
| Deleted Project/file ordinary reads | Active lifecycle plus read permission | `soft-deleted-organization-project-revokes-direct-file-and-project-access` | Deleted Project and linked File denial | Governance cannot reopen deleted content | VERIFIED | Recovery APIs remain separate |
| Native standalone Projects | Native Penpot permission helpers | `standalone-project-and-file-compatibility`; standalone library tests | Native Team and share behavior retained | Logos governance resolver does not widen standalone rights | VERIFIED | Keep separate from Organization Project policy |
| Team-derived Project grants | Explicit approved Team grant plus live scope | Gated tests in `organization-project-team-grants-are-scoped-and-revocable` | Native Team-only denial, grant revoke and membership revoke | Runtime gate remains disabled | NOT APPROVED | Multi-Team precedence and Nitrate are unresolved |
| Nitrate scope and revocation races | Current external scope, local grant state, fail-closed unknown | R12/R13 reconciliation tests are read-only/stubbed | No live licensed Nitrate integration | Unknown Nitrate state must deny | BLOCKED | Requires license, service and owner approval |

## R44 conclusion

R45 added the route coverage but its attempted governance-first resolver
contradicted the approved precedence contract. R45B restores Direct Project >
Organization Governance > gated Team fallback in both resolver paths. The HTTP
suite now proves direct Viewer read-only behavior, governance-only restoration,
Main Merge denial and the comment matrix for active, revoked, cross-Organization
and soft-deleted states.

Team-derived runtime stays disabled. No role hierarchy or Nitrate behavior was
changed.
