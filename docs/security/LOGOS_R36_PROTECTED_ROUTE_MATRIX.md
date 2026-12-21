# LOGOS R36 — Protected Route Authorization Matrix

**Status:** Partial coverage audit.
**Contract:** Direct Project grant, then active Organization governance, then
explicitly enabled Team grant. Governance content access does not set Project
owner/admin flags. Main Merge requires direct Project edit authority.

| Resource or route family | Source enforcement | Expected grant sources | Deleted/lifecycle rule | Existing tests | R36 status |
| --- | --- | --- | --- | --- | --- |
| Project list/read | `projects.clj:189-275`, `permissions.clj:408-450` | Direct, governance, test-only Team | Active Organization only; deleted hidden | `rpc_organization_project_permissions_test`, P0011B | Covered locally; P0011B hosted pending |
| Organization Project bulk list | `projects.clj:409-470`, `permissions.clj:340-405` | Same resolver as single resource | Active Organization; deleted hidden | R34 permissions tests, Main Merge fixtures | Covered locally |
| File read and project file list | `files.clj:410-610` | File resolver and Project resolver | Deleted Project/File hidden | `rpc_file_test`, R34 permissions tests | Covered locally |
| Search | `search.clj:16-119` | Team read gate, then Project bulk resolver | Deleted files/projects filtered | `rpc_file_test` (3 tests), P0011B search cases | Candidate gap: initial CTE does not select governance-only profiles before bulk filtering |
| Comments and unread counts | `comments.clj:248-410` | `files/check-comment-permissions!` plus Project bulk filtering | Deleted Project/File hidden | `rpc_comment_test`, P0011B comment cases | Covered for direct/revocation; governance HTTP coverage pending |
| Assets by object ID | `http/assets.clj:220-350` | File-derived authorization; Team fonts use Team scope | Deleted object and missing association return 404 | P0011B asset cases, HTTP asset tests | Covered locally for negative access |
| File thumbnails/previews | `files_thumbnails.clj:79-430`, `http/assets.clj:413-485` | File read at object association boundary | Deleted/mismatched association denied | `rpc_file_thumbnails_test`, HTTP asset tests | Covered locally; signed URL expiry not tested |
| Fonts | `fonts.clj:52-110` | Team font scope; no Project grant union | Team lifecycle and ownership checks | `rpc_font_test` | Existing native coverage; Logos scoped font matrix pending |
| Library discovery/use | `files.clj:1003-1108`, `binfile.clj:100-210` | File/Project authorization; export integrity checks | Required linked library failure is fail-closed | `rpc_binfile_library_export_authorization_test`, native tests | Covered for export boundary; route matrix pending |
| File/project export | `binfile.clj:100-210`, exporter commands | File/Project read/export checks at execution | Deleted or unauthorized source denied | binfile export and trust-boundary tests | Covered locally |
| Duplicate/move | `management.clj:100-620` | Source and destination Project edit checks | Cross-scope and revoked grants denied | CF7 move authorization, management tests | Covered by focused CF7/native suites |
| Snapshots/history | `files_snapshot.clj:33-280` | Current File authorization; recovery separately authorized | Soft-deleted ordinary reads hidden | `rpc_file_snapshot_test`, Main Merge tests | Covered locally; recovery policy remains separate |
| Branch metadata/reviews | `logos_branches.clj`, `logos_branch_reviews.clj` | Direct Project management authority; reviewer scope | Stale/revoked state masked | R35 Branch Review 43/302, Main Merge 34/275 | Covered locally |
| Main Merge | `logos_branch_reviews.clj`, Main Merge execution path | Direct Project edit only | Not-found masking and transaction recheck | R35 Main Merge suite | Covered locally |
| WebSocket/editor | `http/websocket.clj:430-500` and subscription handlers | Session/File/Branch checks at connection and topic boundaries | Revocation of active session is not immediate | `http_websocket_test` | Connection coverage exists; active-session revocation not proven |
| Shared links/deep links | link handlers and file permission helpers | Explicit share permission or authenticated File permission | Deleted Project content unavailable | link preview and file tests | Native link behavior covered; Logos organization HTTP pending |

## R36 findings

1. The direct-grant precedence correction from R35 is used by single and bulk
   Project permission resolution. Main Merge and Branch Review regressions pass.
2. `search-files` has a source-level candidate gap: its initial `projects` CTE
   selects Team members, direct Project grants and Team grants. It does not
   select an active Organization Owner/Admin who has no direct Project row.
   The later bulk resolver cannot restore a row that the CTE did not return.
   P0011B PostgreSQL 18 execution is required before changing this query.
3. WebSocket authorization is checked at connection/subscription boundaries;
   immediate revocation of an already-open session is not established.
4. Signed URL invalidation is not claimed. Existing object handlers check the
   object association before issuing or redirecting to a URL.
5. Team font routes are native Team-wide behavior and are not treated as
   Organization Project grants.

## Test references

- Main Merge: 34 tests, 275 assertions, 0 failures.
- Branch Review: 43 tests, 302 assertions, 0 failures.
- Role and Organization permissions: 20 tests, 91 assertions, 0 failures.
- CF6 probe: 1 test, 9 assertions, 0 failures.
- Native permission/export: 8 tests, 39 assertions, 0 failures.
- Search focused tests: 3 tests, 6 assertions, 0 failures.

The counts above are local disposable-service runs. They do not replace hosted
Shared Backend, P0011B PostgreSQL 18, or P014A HTTP validation.
