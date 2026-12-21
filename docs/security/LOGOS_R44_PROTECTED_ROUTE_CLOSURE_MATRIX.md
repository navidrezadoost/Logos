# LOGOS R44 — Protected Route Closure Matrix

**Branch:** `development`
**Baseline:** `5b75a9897fb5c4b11ab42ce5b85f9739423e721c`
**Published hosted baseline:** `01509b333175b00b941a61abe7e55ea21f72`
**Hosted evidence:** Run `50850170317`, Attempt 2

This matrix records source and test evidence. A passing related route does not
prove an untested route.

| Route or handler | Expected authorization source | Positive test | Negative/revocation test | Direct Viewer and governance behavior | Status | Remaining risk |
| --- | --- | --- | --- | --- | --- | --- |
| `projects/get-project`, project listings | Direct Project grant, or approved active Organization governance read | `organization-and-project-happy-path`; `owner-without-direct-grant-keeps-governance-access` | `discovery-and-reads-respect-explicit-grant`; `organization-project-viewer-discovery`; revoked grant cases | Viewer is read-only; governance read is separate from admin flags | PARTIALLY VERIFIED | Combined Owner/Admin plus direct Viewer matrix is not a dedicated case |
| `files/get-file`, file discovery/search | Central Project/file resolver | `discovery-and-reads-respect-explicit-grant`; hosted shared suite | Team-only denial, removed grant denial, deleted Project denial | Governance may read approved content; it does not grant edit | VERIFIED | Route-specific Viewer edit matrix should remain explicit |
| Project management and grant RPCs | Direct Project admin/owner authority | `organization-project-grants-are-admin-only`; `organization-project-grant-delegation` | Viewer and Team-only users receive not-found; revocation tests | Governance visibility does not grant grant-management rights | VERIFIED | No remaining defect shown |
| `create-file` and file mutations | Direct Project edit authority | Owner/editor mutation paths in HTTP suite | `organization-project-viewer-discovery` denies Viewer `create-file`; revoked grants deny writes | Viewer remains read-only | VERIFIED | More mutation endpoints can be added to the Viewer table |
| Main Merge | Direct Project edit authority | R35 Main Merge suite; hosted shared suite | Negative governance/Team cases and revocation tests | Governance and Viewer cannot merge | VERIFIED | Explicit direct Viewer plus Owner/Admin case should be added later |
| Branch Review | Project-scoped review authority and current Branch state | `rpc_logos_branch_reviews_http_test.clj`: `review-approval-over-http`, `review-authorization-over-http` | Unrelated user denial, missing reviewer, stale generation | Reviewer authority is separate from governance read | VERIFIED | UX/UI role eligibility remains a product decision |
| `export-binfile` with linked libraries | Read access to root and every linked library | `export-include-libraries-denies-unreadable-linked-library`; `linked-library-discovery-hides-unreadable-files-and-references` | Inaccessible, deleted and cross-Organization linked libraries are hidden or deny the full export | Viewer may export only when route policy grants read/export | VERIFIED | Team-grant export is not production-approved |
| Library relationship metadata | Read access to each visible File/library edge | `organization-library-relationship-metadata-requires-readable-files` | Inaccessible, deleted, revoked and cross-Organization references are filtered | Governance path uses the same resolver | VERIFIED | No confirmed disclosure defect in covered routes |
| Comments and unread metadata | File read/comment permission and share scope | `rpc_comment_test.clj`: `comment-and-threads-crud`; `mark-all-threads-as-read-requires-access-to-the-threads` | Share scope, membership and access denial cases | Direct Viewer comment capability is not fully mapped per route | PARTIALLY VERIFIED | Need an HTTP Organization Project Viewer matrix for all comment mutations |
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

The existing source already contains focused coverage for linked-library export,
comments, assets, thumbnails, WebSocket revocation, deleted resources and
native standalone behavior. R44 found no confirmed production authorization
defect in those covered paths. The direct Viewer plus simultaneous Organization
Owner/Admin case and complete comment mutation matrix remain coverage gaps and
need a future isolated HTTP test before they can be marked `VERIFIED`.

Team-derived runtime stays disabled. No role hierarchy or Nitrate behavior was
changed.
