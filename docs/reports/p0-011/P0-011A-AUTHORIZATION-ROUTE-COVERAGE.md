# P0-011A — Authorization route coverage and creation gate

**Implementation status:** foundation only; Organization Project creation is
**disabled**. No migration, production schema change, runtime activation, or
live application write occurred. Tests use stubbed isolated rows and channels.

## Scope decision

`project.organization_id NULL` means standalone; a non-null value means
Organization-scoped. This one nullable FK is the canonical discriminator.
Do not add `scope_kind`: it duplicates state and creates a mismatch to
maintain. The column is **not added in P0-011A**; current project rows have no
Organization ID. When a later additive migration supplies the column, the
resolver in `permissions.clj` reads it from the database, checks active
`logos_organization.status` and a direct `project_profile_rel` grant without
requiring Organization or Team membership. Native Team and Nitrate owner
fallbacks never grant Organization Project content. It preserves native
not-found errors for denied Project/File reads and writes. This initial rule
does not implement the full static role registry, project-team assignments,
or organization policy restrictions beyond lifecycle status.

## Route matrix

"Covered" means a path reaches the new scope-aware Project/File permission
check when the database row carries `organization_id`. It does **not** mean
Organization Project creation can be enabled. Every uncovered path must be
closed before that gate opens.

| Surface / routes | Current authorization | P0-011A coverage / required work |
|---|---|---|
| `get-project`, pin, rename, delete; `get-project-files`; native file creation and binfile import | `projects/check-read-permissions!` or `check-edition-permissions!` | **Covered** by scoped Project check. Creation of ordinary Projects remains native standalone. |
| `get-projects`, `get-all-projects` | Team read or joined native Team/Project role SQL | **Uncovered:** filter every row through scoped content permission in SQL and ensure pagination/counts match. |
| `get-file`, fragment, page, summary, stats; Workspace bootstrap and viewer bundle | `files/check-read-permissions!` or `perms/get-file-read-permissions` | **Covered** for these calls. Review any file metadata returned before the check. |
| File updates, snapshots, thumbnails, media and file-library link/sync mutations | `files/check-edition-permissions!` | **Covered** through the scoped File edit helper where used. Audit raw storage and background jobs separately. |
| Team search, recent, deleted files, shared libraries, team file restore/permanent delete | `teams/check-read/edition-permissions!`, direct team SQL and some per-file checks | **Uncovered:** filter search/recent/deleted/shared results by scoped Project permission; gate batch mutations per Project/File before change. |
| `get-file-info`, Team users/stats and other project-derived metadata | Narrow file lookup or Team check | **Uncovered:** audit metadata and aggregate side channels; gate any project/file-derived output. |
| `/assets/by-file-media-id`, file thumbnails, file fonts, RPC exports and binfile export | `perms/get-file-read-permissions`, `files/check-read-permissions!` or `projects/check-read-permissions!` | **Covered** for those paths. `/assets/by-id` checks bucket authentication or public object policy, not Project scope: **uncovered** object-to-file provenance and access check. |
| Direct `binfile/v3` library lookup and management/export routes | Some use `bfc/get-file-permissions` or Team permission directly | **Uncovered:** replace direct lookups with scoped helper after preserving import/export policy; inspect all management callers. |
| Share-link creation/deletion, viewer, public-link reads and page scope | File edition and `perms/get-file-read-permissions`; some direct `bfc` lookup | **Partial:** scoped file reads deny a share-only Organization Project request pending explicit share policy. `files_share` admin lookup still uses raw `bfc`; audit all public retrieval and share-page scope before enabling. |
| WebSocket file subscribe, file-topic forwarding, pointer updates | File read at subscribe; formerly no check on forwarding | **Covered** for file topic: read check at subscribe and every forwarded message, purge on denial; pointer updates recheck. Team/profile topic subscription and notifications: **uncovered** Project/File payload filtering and revocation. |
| Nitrate Team organization owner viewer fallback | `perms/get-organization-owner-permissions` | **Covered** at scoped Project/File entry: no fallback for Logos Organization Projects; unrelated Nitrate Team behavior remains native. |
| Plugins, comments, fonts, Webhooks, asset references, management and worker-triggered output | Mix of File/Project helpers and Team/raw SQL checks | **Uncovered pending complete call-site review**; classify each Project/File payload and enforce the scoped resolver at its final boundary. |

The relevant functions are in `projects.clj`, `files.clj`, `permissions.clj`,
`binfile/common.clj`, `files_share.clj`, `search.clj`, `viewer.clj`,
`files_thumbnails.clj`, `media.clj`, `files_snapshot.clj`, `management.clj`,
`http/assets.clj` and `http/websocket.clj`. The Organization list/creation
RPCs in `logos_organizations.clj` concern governance, not Project content.

## Verification

- Focused `backend-tests.rpc-organization-project-permissions-test`: 3 tests,
  22 assertions, 0 failures. Tests cover standalone behavior, owner/member
  without grants, direct grant without Organization membership, disabled and
  archived Organization, not-found denials, and active file subscription
  revocation. These are stubbed unit fixtures; no new schema was installed.
- Changed namespaces loaded under JDK 27.
- Repository lint and formatter entry points were attempted but `clj-kondo`
  and `cljfmt` are not installed (exit 127). This is a validation gap; rerun
  both checks when the tools are available. It does not authorize Project
  creation.

## Next vertical slice: Organization Project creation

After closing every uncovered Project/File disclosure path above and testing
it in an isolated database, add a nullable indexed `project.organization_id`
FK with safe delete behavior. Preserve existing `team_id NOT NULL`, project
IDs, file IDs and native Team/Project relationships. Add an authenticated,
flagged create command that checks active Organization owner/admin governance,
validates the chosen Team's existing edition rights, uses native creation,
quotas, audit and transaction paths, and inserts an explicit Project grant for
the creator. Return scope from Project RPCs; expose only Project-granted rows
on the Organization dashboard. Test list/get/Workspace, sharing, assets,
exports and subscription revocation for external direct grantees, team-only
users, owners without grants and inactive organizations. Keep the creation
command unavailable until route inventory and integration tests pass.
