# Logos Project Authorization Route Inventory

**Status:** Issue #150 source audit, 2026-12-19
**Scope:** Current authorization routes and the bounded resolver integration.

This inventory records the source paths found during the Issue #150 audit. The
Organization Project surface remains disabled unless both
`:logos-organizations` and `:logos-organization-projects` are enabled.

## Current sources of authority

| Scope or operation | Entry point and current helper | Current grant source | Revocation and gaps |
|---|---|---|---|
| Organization Project file read/edit | `backend/src/app/rpc/permissions.clj`: `get-file-read-permissions`, `get-file-content-permissions`, `get-organization-project-permissions` | Live Project in an active Organization plus a direct `project_profile_rel` grant; Team grant fallback is separately gated | The resolver checks Project lifecycle and re-reads grants. Team membership and Nitrate Organization scope are checked only on the gated Team path. |
| Project metadata and project RPCs | `backend/src/app/rpc/commands/projects.clj`: `get-permissions`, `get-read-permissions`, `check-edition-permissions!` | Central permission helpers for Organization Projects; native file permission helper for standalone projects | Project lock serializes direct grant edits with protected writes. Project listings now filter candidates through the shared bulk adapter. |
| Direct grant administration | `backend/src/app/rpc/commands/projects.clj`: `get-logos-organization-project-grants`, `update-logos-organization-project-grant`, `delete-logos-organization-project-grant` | Project Owner/Admin flags in `project_profile_rel` | Writer locks the Project. Role representation is legacy boolean flags, not the approved fixed product-role registry. |
| Project listings | `projects.clj`: `sql:projects`, `sql:all-projects`, `sql:organization-projects-for-profile` | Direct project relation; some native Team paths | SQL predicates duplicate authorization logic and do not resolve Team grants. |
| File listings and recent/deleted/shared files | `backend/src/app/rpc/commands/files.clj`: `sql:team-shared-files`, `sql:library-using-files`, `sql:team-recent-files`, `sql:team-deleted-files` | Bulk effective-read adapter filters candidate Projects and linked library files before shaping | Cross-Project linked-library access has code-level filtering but needs a dedicated HTTP case. |
| File search | `backend/src/app/rpc/commands/search.clj`: `sql:search-files` | Candidate query includes active Team grants; bulk adapter authorizes before shaping results | Team and direct grant paths have positive HTTP coverage. |
| Comments | `backend/src/app/rpc/commands/comments.clj`: `get-comment-threads-sql`, unread Team queries | File thread reads use central permissions; unread rows are bulk-filtered by effective Project read | Positive Team grant HTTP coverage now includes thread and unread results. |
| Branch, Review, Handoff, Merge | `backend/src/app/rpc/commands/branches.clj`, `backend/src/app/rpc/commands/logos_branch_reviews.clj` | File permission checks, with write/merge rechecks and Project locks | These routes inherit the central helper for reads and edits, but role-specific workflow policy remains Issue #153. |
| WebSocket file subscriptions | `backend/src/app/http/websocket.clj` and `backend/src/app/rpc/commands/files.clj` permission helpers | File read checks at subscribe and again for file-bearing messages | Rechecks stop delivery after grant revocation. Team subscriptions separately require native Team read access. |
| File assets, previews, and thumbnails | `backend/src/app/http/assets.clj` and `backend/src/app/http/link_preview.clj` | `get-file-read-permissions`; private Org Project preview metadata is generic | S3 delivery for Org-scoped objects streams through the server and rechecks access before bytes; Team asset cases remain untested. |
| Binary export | `backend/src/app/rpc/commands/binfile.clj` and `backend/src/app/http/assets.clj` | Central root/library authorization plus delivery-time source File checks | S3 export archives stream through the server and recheck source Files before bytes; Team-grant export remains unverified. |
| Team shared assets and fonts | `backend/src/app/rpc/permissions.clj`: `has-team-asset-read-permissions?` and its callers | Checks active Organization Projects through the central resolver | Team-derived access is gated; font/asset route tests for Team grants have not run. |
| Organization directory / administrative visibility | Organization RPCs and `get-organization-owner-permissions` | Organization Owner/Admin | Administrative content visibility is an explicit Issue #151 boundary; no Project Owner is inferred here. |

## R2 route coverage gate

`Yes (test-only)` means the central resolver path runs only when an isolated
test fixture sets its dynamic test opt-in. The general flag parser accepts
unknown `enable-*` names, so an unregistered runtime flag is not used as a
security boundary. Test evidence below comes from isolated local services and
does not represent production rollout.

| Route | Resolver integrated | Direct grants | Team grants | Revocation validated | Passing negative evidence | Rollout |
|---|---|---|---|---|---|---|
| Project/File permission helpers and RPC checks | Yes, central helper | Yes | Yes (test-only) | Team grant revoke-vs-write and membership revoke-vs-write passed at File write boundary | Permission namespace: 10 / 47; HTTP namespace: 41 / 512 | Disabled |
| Project listings | No; direct-grant SQL filters remain separate | Yes | No; Team-derived results fail closed | Team-only listing denial tested; direct viewer appears after explicit grant | HTTP test verifies `get-projects` and `get-all-projects` hide Team-only Project, then show direct viewer grant | Disabled |
| File recent/shared/deleted/library listings | No; SQL filters remain separate | Yes | No; Team-derived results fail closed | Not route-tested for all listing variants | Team-only recent/shared/deleted/library listings remain outstanding | Disabled |
| File search | Partial; SQL still uses direct grants | Yes | No; Team-only result omitted | Search denial for Team-only grant and visibility for direct viewer tested | HTTP namespace verifies File is absent from Team-only search and appears after direct Project Viewer grant | Disabled |
| Comments and unread counts | Partial; SQL still uses direct grants | Yes | No; Team-only threads/counts omitted | Team-only denial and direct viewer thread visibility tested | HTTP namespace covers threads and unread-thread results; broader count variants remain outstanding | Disabled |
| Team grant administration RPCs | Not applicable to content resolver; direct Project Owner/Admin check | N/A | Creates, lists, updates, and revokes explicit grants | Grant revoke-vs-write race passed | Full HTTP namespace: 41 tests / 512 assertions | Disabled |
| Branch, Review, Handoff, Merge | Partial; file permission helpers use the resolver, workflow policy is separate | Yes | Yes (gated) | No Team-grant revoke-vs-merge test | No R2 route-level negative test run | Disabled |
| WebSocket/editor subscriptions and delivery | File checks use central resolver; Team subscription also needs native Team access | Yes | Gated for Project-derived access | No real Team-grant session or delivery-revocation test | Existing permission unit coverage is mocked; Team-derived WebSocket behavior remains unverified | Disabled |
| File assets, previews, thumbnails | Central read helper; private Org preview hides file name and thumbnail id | Yes | Test-only | Direct-grant checks at request and S3 stream boundaries; Team-grant asset races untested | Assets HTTP: 72 / 172; Org HTTP: 41 / 512; standalone link-preview: 16 / 45 | Disabled |
| Team shared assets and fonts | Partial; helper checks Project grants, route adapters remain separate | Yes | Yes (gated through helper) | No real Team-grant revocation test | No R2 font/asset route negative test run | Disabled |
| Binary export | Root and included libraries use central resolver; archive metadata binds source File ids | Yes | Test-only; explicit Team export untested | Direct Project grant revocation after export returns 404; S3 streams recheck sources before bytes | Export HTTP: 7 tests / 32 assertions, exit 0 | Disabled |
| Standalone Penpot Projects | Native Penpot helpers, unchanged | Yes | No Logos Team grant | Existing native behavior covered by the passing compatibility test | `standalone-project-keeps-native-grants` passed | Existing native behavior |

R4 fresh-JVM runs passed: role namespace 6 tests / 15 assertions; permission
namespace 10 / 47; migration 0170 1 / 6; storage metadata 26 / 72; standalone
link-preview compatibility 16 / 45; assets HTTP 72 / 172; Organization
Project HTTP 41 / 512; and export HTTP 7 / 32. Logs use the
`/tmp/logos-i150-r4-` prefix. The HTTP and migration runs used disposable
PostgreSQL 18.7 on loopback port 5432 with tmpfs storage and isolated Valkey 9
on port 6398. No production or shared database was used. The HTTP suite
includes deleted-Project direct-grant revocation, unauthenticated private Org
Project preview masking, and rejection of ownerless temporary objects.

## R4 security qualification

- `get-organization-project-permissions` first queries the persisted Project
  by both Project ID and expected Organization ID and requires
  `deleted_at IS NULL`. The check precedes both direct grants and the Team
  fallback. Its direct-call tests cover deleted Projects and a mismatched
  Organization ID; the real HTTP test confirms a soft-deleted Project revokes
  direct Project and File reads.
- Public link-preview behavior exposed names and thumbnail IDs for any active
  File ID before R4. This was pre-existing baseline behavior and applied while
  Team grants were disabled. The preview query now returns generic metadata
  for Organization Project Files. Standalone File preview titles and images
  remain covered by the 16-test compatibility namespace.
- S3 asset redirects were signed for 24 hours 15 minutes by
  `app.http.assets/default-signature-max-age`. Revoking access cannot invalidate
  an already issued URL; it can remain usable until that signature expires.
  New S3 delivery for Org-scoped objects and source-bound export archives uses
  server-mediated streaming and repeats the authorization check immediately
  before copying bytes. Public standalone asset redirects keep their existing
  path. A transfer already in progress when access is revoked is not cut off.
- New export archives carry source File IDs. Delivery rechecks each source;
  a tempfile with no source list must have a stored matching owner, and missing
  owner metadata fails closed. The storage schema validates source IDs as UUIDs.
- `app.common.flags/parse` converts any `enable-*` name into a keyword, even if
  the flag is not in the registry. Therefore the unregistered
  `:logos-project-team-grants` flag alone was insufficient to keep runtime
  access disabled. Production now also requires a dynamic, test-only opt-in
  whose root value is false; only isolated test fixtures set it true.
- Both one-shot revoke-versus-write tests ran under PostgreSQL's default
  `READ COMMITTED` isolation. The suite does not set a different isolation
  level. The results show the observed lock ordering in those cases; they do
  not establish distributed atomicity with Nitrate or prove Merge races.

## R3 execution details

The canonical checkout stayed on `development` at baseline
`0a57be9faa3ec0aa661f88cd1a7fea01d3b7acda`; the live remote matched at the
start of this run. The HTTP test app used the disposable database
`logos_i150_r3_20261219` on PostgreSQL 18.7, port 5546, and Valkey 9.2.2,
logical database 1, port 6389. The PostgreSQL container used tmpfs and had no
persistent data mount. The test-only Team-grant flag was added inside isolated
fixture `with-redefs`; it is not registered or enabled for normal operation.
The HTTP feature guard used port 34530 and explicitly asserted both database
and Redis URIs.

Commands were run from `backend/` with JDK 27 and this common disposable test
environment (the credentials are local test-only values):

```sh
JAVA_HOME=/usr/lib/jvm/java-27-openjdk
PATH=/usr/lib/jvm/java-27-openjdk/bin:$PATH
PENPOT_TEST_DATABASE_DISPOSABLE=true
PENPOT_TEST_DATABASE_URI=postgresql://127.0.0.1:5546/logos_i150_r3_20261219
PENPOT_TEST_DATABASE_USERNAME=logos_test
PENPOT_TEST_DATABASE_PASSWORD=logos_test_only
PENPOT_TEST_REDIS_URI=redis://127.0.0.1:6389/1
```

The HTTP run also set `PENPOT_FLAGS=enable-backend-asserts`, the
`PENPOT_P013BE_HTTP_ENABLE=1` disposable guard, expected database name
`logos_i150_r3_20261219`, exact expected database and Redis URIs matching the
values above, and `PENPOT_P013BE_HTTP_PORT=34530`. The export run set
`PENPOT_ADMINS=p017a-admin@example.test`, its `PENPOT_P017A_HTTP_*` database
and Redis values to the same isolated services, and port 34541.

Test commands and authoritative logs:

```text
clojure -Sthreads 1 -M:dev:test --focus backend-tests.rpc-logos-project-roles-test
  -> 6 tests / 15 assertions, exit 0
  -> /tmp/logos-i150-r3-roles-test.txt
clojure -Sthreads 1 -M:dev:test --focus backend-tests.rpc-organization-project-permissions-test
  -> 8 tests / 45 assertions, exit 0
  -> /tmp/logos-i150-r3-permissions-test.txt
clojure -Sthreads 1 -M:dev:test --focus backend-tests.migrations-logos-project-team-grants-test
  -> 1 test / 6 assertions, exit 0
  -> /tmp/logos-i150-r3-migration-test.txt
clojure -Sthreads 1 -M:dev:test --focus backend-tests.rpc-organization-project-http-test
  -> 38 tests / 500 assertions, exit 0
  -> /tmp/logos-i150-r3-http-final.txt
clojure -Sthreads 1 -M:dev:test --focus backend-tests.rpc-binfile-export-http-test
  -> 7 tests / 32 assertions, exit 0
  -> /tmp/logos-i150-r3-export-final.txt
```

The two HTTP race tests each ran once. A dedicated PostgreSQL connection held a
transaction-scoped File advisory lock while the real HTTP `update-file` request
parked. The owner then committed either Project-Team grant revocation or Team
membership removal in a separate transaction. Only after the revocation was
visible did the holder commit and let the writer continue. Both writes then
failed with not-found and the File revision stayed unchanged. This proves the
observed lock ordering for those one-shot cases. The test did not query or
record the transaction isolation level. It does not prove Merge or Nitrate
move safety.

The focused lint and format commands were attempted with `pnpm run lint:clj`
and `pnpm run check-fmt:clj` from `backend/`; both exited 127 because `clj-kondo`
and `cljfmt` are not installed in this execution environment. `git diff
--check` passed. Formatting and lint therefore remain unverified.

## Fixed role capabilities and precedence proposal

The product contract removes `PRODUCT_DESIGNER`, keeps UX/UI Designer and UX
Researcher, and requires explicit capability boundaries. It does not approve
the full content-capability map or an ordering between simultaneous Team
roles. The values below are the current fail-closed implementation proposal,
not a final product hierarchy. Project Owner authority is direct-person only;
Organization Owner/Admin are governance roles and are outside this Project
grant selector.

| Role | Current fixed capabilities | Team priority | Review, Handoff, Main, and Merge boundary |
|---|---|---:|---|
| Project Owner | Project manage, content read/edit | Direct grant only; direct role wins over any Team role | Project policy controls Merge, exceptions, and separate Main-edit grants; no generic Main or Merge bit |
| Head of Design | Content read only | 1 (proposal) | No inherent review approval, Handoff acknowledgement, Main edit, Merge, or bypass; policy may grant specified workflow authority |
| UX/UI Designer | Content read/edit, request Design Review | 2 (proposal) | Review request is distinct from review approval; no inherent Handoff acknowledgement, Main edit, or Merge |
| Developer | Content read/edit | 3 (proposal) | May acknowledge only an assigned Handoff under workflow policy; no inherent Main edit or Merge |
| UX Researcher | Content read | 4 (proposal) | No edit, Review/Handoff decision, Main edit, or Merge capability in the current map |
| Project Viewer | Content read | 5 (proposal) | No edit, Review/Handoff decision, Main edit, or Merge capability in the current map |
| Organization Owner/Admin | Not in the Project grant registry | Not ranked | Governance visibility and any bypass remain separate policy decisions; role name alone grants no Project Merge or Main-edit capability |

Selection examples (proposed precedence only):

| Active grants | Selected role | Effective permissions |
|---|---|---|
| Head of Design + UX/UI Designer | Head of Design | Read only; no edit or review-request permission is unioned in |
| UX/UI Designer + Developer | UX/UI Designer | Read, edit, and request Design Review |
| Developer + UX Researcher | Developer | Read and edit |
| Same role granted by two Teams | That role from the lexically smaller Team UUID | Only that role's fixed capabilities |
| Direct Project Viewer + Team UX/UI Designer | Direct Project Viewer | Read only; direct grant takes precedence |
| Direct grant removed while Head + UX/UI Team grants remain | Head of Design | Read only under the proposed order |
| Direct grant removed and no valid Team grant remains | None | Deny |

No generic role grants Merge or Main edit. Project policy and explicit Main
grants govern those operations. Direct Main access bypasses Branch Review and
Handoff stages but still requires activity tracking.
Keep Team-derived access disabled until the role order and any open capability
choices receive approval and the route coverage gate below is satisfied.

### Role selection decision matrix

The hierarchy below is a deterministic technical proposal, not an approved
product ranking. The pure resolver tests cover role selection and capability
non-union. Integration-level membership, Organization scope, and revocation
checks remain separate and are not proven by these unit tests.

| Case | Effective role and source | Fixed capabilities | Removal or revocation result | Design edit | Main edit / Merge |
|---|---|---|---|---|---|
| Head of Design + UX/UI Designer Teams | Head of Design, from the matching Team with the stable Team ID tie-break | Content read | Removing Head grant selects UX/UI Designer while its grant and membership remain valid | No | Explicit grants/policy only |
| UX/UI Designer + Developer Teams | UX/UI Designer, from its Team | Content read/edit, request Design Review | Removing UX/UI grant selects Developer while valid | Yes | Explicit grants/policy only |
| Developer + UX Researcher Teams | Developer, from its Team | Content read/edit | Removing Developer grant selects UX Researcher while valid | Yes | Explicit grants/policy only |
| Project Viewer + UX/UI Designer Teams | UX/UI Designer, from its Team | Content read/edit, request Design Review | Removing UX/UI grant selects Project Viewer while valid | Yes | Explicit grants/policy only |
| Same role from multiple Teams | That role, from the lexically smallest Team ID | Capabilities of that role only | Removing the selected grant chooses the next valid same-role Team; removing membership or all grants denies this source | Role-dependent | Explicit grants/policy only |
| Direct Project Viewer + Team UX/UI Designer | Direct Project Viewer | Content read | Removing direct grant falls back to the highest valid Team role | No | Explicit grants/policy only |
| Direct grant removed | Highest-ranked active and in-scope Team grant; no fallback to Organization membership | Capabilities of the selected role only | No valid Team grant means deny | Role-dependent | Explicit grants/policy only |
| Highest-ranked Team grant revoked | Next active, in-scope Team grant | Capabilities of the newly selected role only | No remaining valid Team grant means deny | Role-dependent | Explicit grants/policy only |
| Team membership removed | No grant from that Team; another eligible Team grant may still apply | Recomputed from remaining grants | Must deny the removed Team as soon as the authorization boundary observes the change | Role-dependent | Explicit grants/policy only |
| Team Organization scope changes | No grant from a Team outside the Project Organization | None from the out-of-scope Team | Resolver must fail closed after Nitrate reports the changed scope | No access from that Team | Explicit grants/policy only |

The tests do not establish Nitrate move/detach race safety or authorization
after a live WebSocket subscription. Cross-Project linked-library filtering
also needs a dedicated HTTP case.

### Bulk discovery adapter equivalence contract

The discovery adapter accepts Project IDs already returned by a
bounded backend query and returns a server-side map of authorized Project
IDs to the same established permission shape used by the central resolver. It
reloads each candidate's live Project and active Organization state from
PostgreSQL. It reads direct grants and active Team grants with active local
Team membership in bulk. Any direct grant wins before Team resolution. For
Team candidates, one batched Nitrate lookup validates Team-to-Organization
scope; active Organization membership is checked once per distinct
Organization that has an in-scope candidate grant. Nitrate failure, missing
Team data, deleted Projects, inactive Organizations, missing membership or
revoked grants produce no Team-derived access. No result is cached.

Team roles will use `app.rpc.logos-project-roles/resolve-role` and its existing
fixed role registry. The adapter will not derive capabilities in SQL or merge
capabilities from multiple grants. Candidate rows remain internal to the
Backend, and each route must filter them before shaping names, IDs, counts,
thumbnails, comments or library relations for its response. Standalone
Projects keep their existing native Team and share-link checks. The
test-only Team-grant opt-in remains required; runtime configuration alone
cannot activate this path.

## R6 qualification progress (2026-12-20)

This update records the shared bulk effective-read adapter and route changes
completed in R6. Team grants remain behind the test-only opt-in; production
runtime activation is still disabled. `PARTIAL` means a route family still
needs its full negative, compatibility, lifecycle, or concurrency matrix.

| Route / function | Required authority | Direct grant | Team grant | Revocation boundary | Negative test evidence | Compatibility | Status |
|---|---|---|---|---|---|---|---|
| `projects/get-projects`, `get-all-projects`, `get-logos-organization-projects` | Effective Project read role | Shared bulk adapter | Active direct and Team grants resolve using the same role registry | Fresh query-time read | HTTP suite covers Team grant visibility, direct viewer precedence, and standalone paths | Native standalone list paths retained | PARTIAL |
| `files/get-team-recent-files`, `get-team-deleted-files`, `get-team-shared-files`, `get-library-file-references`, `get-file-libraries` | Effective read role for each returned File and referenced library | Candidate Project IDs pass through shared bulk adapter | Active direct and Team grants resolve before File and relation shaping | Fresh query-time read | HTTP suite covers recent/shared/deleted visibility and revocation; linked-library cross-Project case remains untested | Standalone routes retain native permission checks | PARTIAL |
| `search/search-files` | Effective read role and native Team search scope | Shared bulk adapter after active direct/Team candidate query | Active Team grants can contribute candidates and are checked before shaping | Fresh query-time read | HTTP suite covers Team grant visibility and direct viewer visibility | Standalone Team search retains native Team rules | PARTIAL |
| `comments/get-comment-threads`, `get-comment-thread`, `get-comments`, `get-unread-comment-threads`, `get-profiles-for-file-comments` | Effective read/comment permission plus share-link page scope where supplied | Central resolver for File calls; shared bulk adapter for unread Team rows | Team grants are resolved before thread results/counts are returned | Fresh query-time read | HTTP suite covers positive Team thread/unread results and cross-scope/revocation denial | Share-link page filtering and standalone checks retained | PARTIAL |
| `comments/create-comment-thread`, `create-comment`, updates and deletes | Effective comment/edit authority and native comment policy | Central File/comment permission checks | Team-derived writes not qualified end-to-end | Mutation-time helper; concurrent Team revoke behavior unverified | No Team-grant write matrix or revoke race evidence | Existing standalone comment rules retained | PARTIAL |
| `binfile/export-binfile` and linked-library authorization | Read access to root and every included library | Central resolver; R4 archive download recheck evidence | Team-grant export not exercised | At export creation and archive download for source-bound archives | R4 direct revocation and unreadable-library tests; no Team-grant/multi-Project matrix | Standalone export path retained | PARTIAL |
| `websocket/:subscribe-file` and file-bearing delivery | Effective read role for each subscription and delivered File | Central resolver and existing recheck paths | No real Team-grant session and delivery-revocation test | Message delivery recheck needs real WebSocket qualification | Existing tests cover direct/native revocation; Team-derived delivery remains unproven | Native Team subscriptions remain separately scoped | PARTIAL |
| `http.assets` object, thumbnail, media and font routes | Effective read role bound to the source File or authorized Team asset scope | Request and protected stream checks covered by R4 | Team-derived route matrix not run | Request and immediately before protected stream bytes; signed URL expiry limitation remains | R4 direct/anonymous tests; no full Team-grant asset and revoke matrix | Public and standalone paths retain their native behavior | PARTIAL |
| File write versus Team grant or membership revocation | Effective edit role at the Project serialization boundary | Existing direct path retained | R4 one-shot PostgreSQL races passed; no R5 repeat | Project row lock and fresh permission check | R4 grant and membership write races only | Native write and Branch behavior retained | PARTIAL |
| Merge versus Team grant revocation | Existing Merge authority plus a fresh effective authorization check | Existing Merge path | Not tested with Team grant revocation | Merge mutation boundary not established for this race | No real revoke-versus-Merge result | Native Branch/Merge flow must remain unchanged | BLOCKED |
| Nitrate Team move/detach versus Project grant | Current Team-to-Organization scope | Not applicable | Resolver validates current Nitrate scope; distributed race is unresolved | Cross-system atomic boundary is not established | No controlled concurrent Nitrate integration result | No claim of distributed atomicity | BLOCKED |
| Migration 0170 upgrade, concurrent grants and restore | Schema and grant-state integrity | R4 isolated migration test passed | R4 isolated migration test passed | PostgreSQL constraints and grant writer locks; restore not demonstrated | R4 migration test only; no R5 latest-schema/restore run | Additive migration; no production database touched | PARTIAL |

In R6, `backend-tests.rpc-organization-project-http-test` passed 41 tests and
524 assertions, `backend-tests.rpc-organization-project-permissions-test`
passed 10 tests and 47 assertions, and `backend-tests.rpc-logos-project-roles-test`
passed 9 tests and 36 assertions on JDK 27 with disposable isolated PostgreSQL
18.7 and Valkey 9.2.2. Broader concurrency, WebSocket, and export matrices
were not run. `cljfmt` passed across backend
source and test files, and `clj-kondo` passed on all changed production source
files with zero warnings or errors.

## Schema observations

- `project_profile_rel` stores native booleans `is_owner`, `is_admin`, and
  `can_edit` (`0003-add-project-tables.sql`). Existing direct grant APIs use
  these flags.
- `team_project_profile_rel` stores a user-specific Team/Project relation and
  `is_pinned` (`0028-add-team-project-profile-rel-table.sql`). Its key was
  changed to a surrogate ID while retaining uniqueness on
  `(team_id, project_id, profile_id)` (`0091-mod-team-project-profile-rel-table.sql`).
  This relation currently represents personal pin state; it is not an access
  grant and must not be treated as one without an explicit new grant field and
  validated grant-writing path.
- `project.team_id` is the native owning Team. Organization-to-Team membership
  is resolved through Nitrate, not a local `team.organization_id` column.
- The pre-change migration chain ends at `0169-add-logos-merge-result-snapshot.sql`.
  Migration `0170-add-logos-project-team-grants.sql` is registered and was
  validated against isolated PostgreSQL 15.20; the HTTP test app also applied
  it against isolated PostgreSQL 18.7.

## Resolver integration boundary

The central file permission helper is the first enforcement point. It now
checks that the Project is live and still belongs to the supplied Organization.
Project listings, Team File lists, search, and unread Team comments now use a
shared bulk effective-read projection before Team-derived results can be
returned. Binary export now checks each included
File through the central resolver and binds the temporary archive to those
source ids for delivery-time authorization. Native standalone Project checks must keep their existing
Penpot path. Organization membership and native Team membership alone must
not create a Project grant. Organization Owner/Admin visibility, direct Main
editing, workflow policy, and user-facing administration remain outside this
Issue #150 increment.

## Test coverage found

- `backend/test/backend_tests/rpc_organization_project_permissions_test.clj`
  covers standalone native compatibility, denial without a direct grant,
  direct collaborator access, inactive Organization denial, and WebSocket
  revocation checks.
- `backend/test/backend_tests/rpc_organization_project_http_test.clj` covers
  the real Organization Project grant API boundary, Team grant create/list/
  update/revoke, denial after revoke, direct-grant precedence, Team fallback
  inside the isolated fixture, deleted-Project denial, private preview masking,
  and ownerless-tempfile denial. R4 passed 41 tests / 512 assertions.
- `rpc_logos_cf4_team_revocation_test.clj`,
  `rpc_logos_cf6_team_revocation_test.clj`, and
  `rpc_logos_cf7_team_revocation_test.clj` cover native Team revocation races.
- rpc_logos_project_roles_test.clj covers direct precedence, Team fallback,
  deterministic selection, invalid/revoked grants, unsupported roles, and
  the UX Researcher capability boundary.
- `rpc_organization_project_permissions_test.clj` covers same-scope Team
  access only with its test opt-in, runtime-flag denial, direct Organization
  mismatch, direct precedence, deleted-Project denial, inactive-member denial,
  Nitrate scope/membership failures, revoked-role denial, and read-only UX
  Researcher behavior. R4 passed 10 tests / 47 assertions.
- `migrations_logos_project_team_grants_test.clj` passed 1 test / 6 assertions
  on an isolated disposable PostgreSQL 15.20 schema; R3 reran it on PostgreSQL
  18.7 with the same result.
- Real File-write races now cover Team grant revocation and Team membership
  revocation. Nitrate Team move/detach and grant-revocation-vs-Merge are not
  proven as concurrent operations. R7 adds Team-grant WebSocket delivery and
  linked-library export/discovery coverage. Team-grant font behavior and some
  route variants remain unqualified.

## Issue #150 implementation state

- backend/src/app/rpc/logos_project_roles.clj defines Project Owner as a
  direct-person role and the Team roles head-of-design, ux-ui-designer,
  developer, ux-researcher, and project-viewer. Organization Owner/Admin
  roles are outside this registry. PRODUCT_DESIGNER is rejected. Generic
  roles do not carry Merge or Main-edit capabilities.
- The multiple-Team order is an engineering proposal:
  Head of Design > UX/UI Designer > Developer > UX Researcher > Project
  Viewer. The approved product contract requires determinism but does not
  order roles. CTO review is required before enabling Team-derived
  authorization.
- backend/src/app/migrations/sql/0170-add-logos-project-team-grants.sql adds
  a separate role-bearing grant table. It does not reuse the personal pin
  relation. The table stores Organization, Project, Team, role, status,
  grantor, modifier, revoker, and timestamps; it enforces Project/Organization
  scope, fixed roles, one active Team grant per Project, and revocation state.
  It has no backfill.
- Rollback is additive: leave the new table in place, keep the Team-grant gate
  and Organization Project flags off, and retain grant rows for review. Do not
  drop the table in a live rollback. A database restore is only needed if the
  migration itself corrupts schema state; no production migration was run.
- backend/src/app/rpc/commands/projects.clj adds Project Owner/Admin-only
  Team grant listing, upsert, and revoke operations. Grant creation checks the
  Project and Team in the database and checks the Team's Organization through
  Nitrate. The RPC schemas reject client permission flags.
- backend/src/app/rpc/permissions.clj reads only active grants for active
  local Team memberships and active Nitrate Organization membership, checks
  current Team Organization scope through Nitrate, applies direct-grant
  precedence, and returns only the established access booleans. Organization
  membership alone still grants no Project access. Provenance stays inside
  the server path.
- Team membership revocation in teams.clj locks Projects with an active Team
  grant, serializing it against protected Project writes. Nitrate Team moves
  and detaches lock affected Projects and reject scope changes while active
  grants remain.
- The Team-grant resolver needs both the `:logos-project-team-grants` keyword
  and `*enable-team-project-grants-for-tests*`, which defaults to false and
  cannot be set through runtime configuration. Isolated permission and HTTP
  fixtures alone set this dynamic test opt-in. Keep it false in production;
  route coverage and multiple-Team role precedence still need approval.

## R8 route audit and evidence

- `get-file-libraries` filters linked library ids through the effective-read
  resolver before returning metadata. The R7 HTTP test verifies that an
  ungranted root reader cannot discover a private library, and that an active
  same-Organization Team grant makes the library visible.
- `get-library-file-references` now requires access to each referencing File's
  Project. For standalone Projects it checks active native Team membership;
  for Organization Projects it uses the effective direct-or-Team resolver.
  It also excludes deleted Projects. The HTTP test verifies that a library
  owner cannot learn the identity or name of an inaccessible standalone
  reference, and that authorized root readers can see references after a Team
  grant.
- Binary export's deferred callback now carries the authenticated profile id
  into per-library authorization. A real HTTP test verifies that a Team
  `project-viewer` export includes both root and linked library JSON entries,
  and that the archive asset plus linked media routes deny delivery after the
  grant is revoked. Previously issued object-storage signed URLs remain
  usable until expiry where the route cannot recheck them; this test covers
  the application asset endpoint.
- Export keeps Contract A: if a required linked library is unauthorized, the
  whole export fails before producing an archive. It must not silently omit
  the library and return an incomplete but apparently valid archive.
- A real authenticated WebSocket test verifies delivery to an active Team
  grantee and removal of the subscription after grant revocation, while a
  direct Project Owner keeps receiving events.
- R8 verification passed: `rpc-organization-project-http-test` 46 tests /
  598 assertions; the new metadata test passed 1 / 24 and the new Team-font
  HTTP test passed 1 / 12 within that suite. `rpc-organization-project-permissions-test`
  passed 10 / 47;
  `rpc-logos-project-roles-test` 9 / 36;
  `migrations-logos-project-team-grants-test` 1 / 6;
  `rpc-binfile-library-export-authorization-test` 8 / 39;
  `rpc-binfile-export-integrity-test` 14 / 90; `http-assets-test` 72 / 172;
  `rpc-file-thumbnails-test` 23 / 803; `http-websocket-test` 12 / 36;
  Team-writer serialization 11 / 76; lock-order 2 / 2;
  Main-merge HTTP 6 / 79; and binfile-export HTTP 7 / 32. Each passed with
  zero failures in isolated test services.
- `rpc-font-test` passed 18 tests / 197 assertions in the supported development
  container. The earlier 42 failures came from the host environment lacking
  `woff2sfnt` and `sfnt2woff`; the WOFF fixtures were valid. The new real HTTP
  Team-font test proves denial before grant, access after a `project-viewer`
  Team grant, denial after grant revoke, and denial after Team membership
  removal.
- Repository quality checks passed in the supported container:
  `cljfmt 0.16.6 check --parallel=true src/ test/` and
  `clj-kondo v2026.10.20 --fail-level error --config-dir ../.clj-kondo
  --lint ../common/src src/`, both exit 0 with zero errors and warnings.
- Nitrate was stubbed in route tests. Production Nitrate move/detach behavior
  was source-reviewed, but distributed atomicity across PostgreSQL and
  Nitrate is not proven. Direct Project-grant revocation racing Main Merge is
  covered by CF3; explicit `logos_project_team_grant` revocation racing Merge
  remains untested.
- The Team-grant feature remains disabled by default. These test results do
  not authorize enabling it in production or approve the proposed multiple-
  Team role precedence.

## R9 bounded concurrency and Nitrate qualification

- **Direct Project grant and Merge ordering:** Proven with real PostgreSQL
  connections. CF3 C1 and C3 denied direct and approved Main merges after a
  `project_profile_rel` grant was demoted before the merge acquired its
  Project lock. No merge ledger row, target revision, snapshot, or activity
  mutation was committed.
- **Merge acquires authority before revocation:** Proven with real PostgreSQL
  connections. CF3 C2, C3b, and C5 showed the direct-grant writer waiting
  behind the merge's shared Project lock; the authorized merge committed first
  and the later writer completed. No deadlock was observed.
- **Team membership and writer serialization:** Proven at the PostgreSQL
  boundary by CF7. These tests use native `team_profile_rel` membership and
  Team roles, not explicit `logos_project_team_grant` rows. Team writer tests
  passed 11 tests / 76 assertions. Lock graph passed 1 / 3 and lock-order
  passed 2 / 2, with no new `40P01`.
- **Explicit Logos project-Team grant revocation versus Merge:** Unverified.
  No CF3 or CF7 test inserts, demotes, or revokes a
  `logos_project_team_grant` row. The approved product contract defines Main
  editing as a separately granted capability and says a role name or Team
  membership alone does not grant Merge or Main-edit authority. The current
  Merge path therefore has no valid Team-only actor for this scenario without
  an additional, explicitly approved Merge capability. This boundary must not
  be represented as proven by the direct-grant or native Team-membership
  tests.
- **Isolation and diagnostics:** The disposable PostgreSQL service reported
  `READ COMMITTED` and version `18.7`. CF3 used a 1500 ms lock timeout for
  blocked writer probes; CF7 used a 200 ms deadlock timeout where applicable.
  These results prove the observed PostgreSQL serialization only.
## R10 Team-grant and Nitrate result

- **Nitrate evidence status:** Live Nitrate integration is blocked in this
  environment. Only disposable PostgreSQL and Valkey services were available;
  no Nitrate/Admin Console service, compatible bootstrap, shared key, test
  credentials, or state-inspection endpoint was provisioned. The source
  references the disposable Admin Console image in
  `docker/images/docker-compose.yaml` and the backend
  `PENPOT_ADMIN_CONSOLE_URI` setting. A valid live test needs that isolated
  service plus its database/API bootstrap before move, detach, timeout,
  partial-failure, retry, and idempotency cases can be run. Stubs cannot be
  reported as live distributed evidence.
- **Scope-change guard:** The production path locks every active Project row
  for the affected Team grants and rejects a move or detach with
  `:team-has-active-project-grants` before the external Nitrate call. When the
  external call fails, the transaction must fail closed and must not commit a
  local scope change. This is a local transaction guarantee, not distributed
  atomicity.
- **Cross-store failure boundary:** PostgreSQL and Nitrate do not share a
  transaction. If Nitrate succeeds and the later PostgreSQL commit fails, the
  external scope may have changed while local active grant rows remain stale.
  The resolver must deny access until the Team scope, membership and local
  grant rows agree; no stale row is an authorization override.
- **Recovery plan:** Detect uncertainty from an external success followed by a
  local commit error, timeout with unknown remote outcome, or reconciliation
  mismatch. Suspend or revoke affected local Team grants before repair, record
  the operator and reason through the existing grant audit path, query Nitrate
  for current scope before retrying, and retry only idempotent operations whose
  current state is known. Ambiguous retries stop for operator reconciliation.
  A periodic worker is not implemented or authorized; the smallest approved
  mechanism is an operator-run reconciliation command/report that compares
  Nitrate Team scope with active `logos_project_team_grant` rows and Project
  organization. No distributed atomicity claim is made.
- **Required security outcome:** The resolver rechecks current Team scope and
  membership for content authorization. A stale Team grant cannot authorize a
  Project after the resolver observes that Nitrate moved or detached the Team,
  but this live cross-store transition remains untested.

The R9 suites ran on JDK 27 with disposable PostgreSQL 18.7 and Valkey 9.
Successful logs are stored under `/tmp/logos-r9-`. The host `rpc-font-test`
run remains environment-limited because the host lacks `woff2sfnt` and
`sfnt2woff`; the supported-container result from R8 remains the authoritative
font result. Team-derived runtime access remains disabled, and the proposed
Team-role precedence remains unapproved.

## Audit conclusion

R8 closes the previous host-tooling gap and adds privacy checks for boolean,
count and aggregate library metadata. `has-file-libraries`, `get-library-usage`
and `get-file-stats` now count only linked Files and libraries that the caller
can read; deleted Files and Projects are excluded, standalone Team access is
preserved, and direct or Team Project grants use the existing bulk resolver.
Team-grant font routes are covered by real HTTP tests. Direct Project grant
serialization and native Team-membership writer ordering are proven at their
stated boundaries, while explicit `logos_project_team_grant` revocation versus
Merge and live Nitrate move/detach behavior remain unproven. The Team-grant
gate stays disabled pending CTO review. Previously issued signed
object-storage URLs remain outside application revocation control until expiry.

## R12 read-only Nitrate reconciliation

- **Supported license route:** The checkout exposes an operator activation-code
  request and redemption flow through `app.rpc.commands.nitrate`, backed by the
  existing `app.nitrate` client. No activation code, isolated license manager,
  or test license is present in this repository or disposable environment.
  Licensed Nitrate mutations therefore remain BLOCKED.
- **Reconciliation diagnostic:**
  `app.rpc.logos-team-scope-reconciliation/get-report` is a bounded, explicit,
  read-only operator diagnostic. It compares active
  `logos_project_team_grant` rows and Project/Organization/Team lifecycle state
  with one batched Nitrate Team-to-Organization read. It reports MATCH,
  MISMATCH, UNKNOWN, or ERROR, redacts credentials and response bodies, and
  keeps the existing permissions resolver as the authorization boundary.
- **R12 evidence:** 4 focused tests / 9 assertions passed for matching,
  mismatching, missing and invalid scope, inactive external Organizations,
  bounded output, and batched lookup behavior. Live licensed scope lookup,
  move/detach, cross-store atomicity, and explicit Team-grant-versus-Merge
  serialization remain unproven. Team-derived runtime access stays disabled.

## R13 reconciliation correction

- Nitrate service failures now use a typed result and classify every affected
  grant as `UNKNOWN / nitrate-unavailable`; successful empty responses keep
  `UNKNOWN / nitrate-team-scope-missing`; malformed scope is
  `ERROR / nitrate-scope-invalid`.
- Local reconciliation uses left joins and reports missing Project,
  Organization, or Team references as explicit errors. Deleted Projects and
  Teams and inactive Organizations remain uncertain and fail closed.
- Database reads use a validated limit from 1 through 1,000 and query one
  lookahead row. The report returns at most the requested limit and sets
  `truncated?` only when the extra row exists. Revoked grants remain excluded.
- The helper is not an RPC or HTTP endpoint. It has no trusted public caller;
  direct operator invocation must occur through trusted backend tooling. No
  public caller-supplied profile id can inventory grants.
- R13 passed 9 tests / 35 assertions for the reconciliation namespace, including
  real PostgreSQL execution with migration 0170. The existing Project
  permission suite passed 10 tests / 47 assertions. Team-derived runtime access
  remains disabled.
