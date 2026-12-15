# P0-012A — Native Branch foundation

**State: P0-012A COMPLETE — BRANCH FOUNDATION VERIFIED IN ISOLATION.**
The Branch domain and its minimum lifecycle are implemented behind the
`:logos-branches` flag, which is OFF by default. No live migration,
deployment, feature activation or push was done. Live PostgreSQL `5433` and
live frontend `3449` were not started or touched.

## Runtime evidence

| Fact | Value |
|---|---|
| Base revision | `a97683d740` |
| PostgreSQL | 18.6 on `127.0.0.1:5544`, database `penpot_p012a_test` |
| Migration ledger | 176; `0161-add-logos-branch-tables` applied to the isolated database only |
| Feature flag | `:logos-branches`, absent from `flags/default`, denied by every command while off |
| Live runtime | `5433` and `3449` not listening; no live write, migration or restart |
| Formatting | `cljfmt check` — all changed files formatted correctly |
| Lint | `pnpm run lint:clj` exits 127: `clj-kondo: command not found` (not installed in this environment) |
| Branch suite | `backend-tests.rpc-logos-branches-test` — 6 tests, 74 assertions, 0 failures |
| Affected suites | file 50/490, team + logos organizations + organization owner permissions 81/520, organization project permissions 4/24, all passing |

## Architecture decision: branch scope is the File

**VERIFIED SOURCE FINDING.** Every native primitive that carries a mutable
head is keyed by file id:

- `file.revn` and `file_change(file_id, revn, …)` — `0022-add-project-tables`
  and the file update path in `app.rpc.commands.files-update`.
- `file_data(file_id, id, type, …)` with `type` `main`, `snapshot`,
  `fragment` — `0141-add-file-data-table`, `app.features.fdata`.
- `file_media_object.file_id` and `file_profile_rel.file_id` —
  `0003-add-project-tables` and later media migrations.
- Snapshots are `file_change` rows with `label` plus `file_data` rows of type
  `snapshot` — `app.features.file-snapshots`.
- Content permission resolution is per file — `app.rpc.permissions`
  (`get-file-content-permissions`, `get-file-read-permissions`).

A Project-wide branch would have to fork `file.revn`, `file_change` and
`file_data` for every file at once and would break the native revision
contract. A File-scoped branch reuses those primitives unchanged.

**Decision.** A Branch belongs to one source File. Main keeps the original
file id. A branch owns a copied native file row in the same Project, created
through the existing copy path (`bfc/get-file`, `bfc/process-file`,
`bfc/insert-file!`) that `duplicate-file` already uses. The source file is
loaded with `:migrate? false`, so creation never writes to Main. Branch
revision history starts from the copied revision and is independent of Main.

Branch working files are branch content, not standalone files. The dashboard
project list, project file counts, file search, team statistics, project
duplication and team export exclude them through
`NOT EXISTS (SELECT 1 FROM logos_branch … AND NOT is_main)`.

## Schema — migration `0161-add-logos-branch-tables`

Additive only: one new table, no column on `team`, `project` or `file`.

| Column | Purpose |
|---|---|
| `id` | Immutable branch identity. For Main it equals the source file id |
| `file_id` | Lineage root; all branches of one file share it |
| `branch_file_id` | Native working file that owns the branch revision stream |
| `name` | Unique per source file, case-insensitive; `main` reserved |
| `is_main` | Exactly one Main row per file (partial unique index) |
| `created_by` | Immutable creator attribution, `ON DELETE SET NULL` |
| `source_branch_id` | Ancestry; Main has no parent |
| `source_revn` | Source revision at creation |
| `source_snapshot_id` | Optional retained snapshot; no FK because revision rows are collected |
| `status` | `active` or `archived` |
| `created_at`, `modified_at` | Timestamps |

Constraints: one Main per file, one branch per working file, unique
case-insensitive name per file, Main identity check
(`id = file_id = branch_file_id`, name `main`), and a branch working file
must differ from the source file.

## Commands

All commands are closed-schema, authenticated, gated by `:logos-branches`,
and registered in `app.rpc` through `app.rpc.commands.logos-branches`.

| Command | Rule |
|---|---|
| `create-logos-branch` | Requires native File edit permission on the source. Copies the source into a new working file, inserts the creator's file-owner relation, copies media relations (new relation ids, shared storage objects) and library relations, then records the branch in the same transaction |
| `get-logos-branches` | Requires File read permission. Returns Main first, then branches. Main is synthesized with the source file id before the first branch row exists |
| `get-logos-branch` | Requires File read permission on the branch source. A branch id from another Project, Team or Organization resolves to not-found |
| `switch-logos-branch` | Requires File read permission. Returns the effective context (branch id, working file id, revision, permissions). Stateless in this slice |

Authorization reuses `files/check-read-permissions!` and
`files/check-edition-permissions!`, so an Organization Project requires an
explicit Project grant; Team membership alone never grants content access.
Branch creation rejects a branch working file as a source; branching from a
branch is a future ancestry feature.

## Route coverage

| Route | Enforcement |
|---|---|
| Branch create/list/read/switch | Source File read or edit permission, evaluated per request |
| Native `get-file`, `update-file` on a branch working file | Existing File permission resolver; Organization Projects require the Project grant |
| Project file list, project counts, search, team stats | Branch working files excluded |
| Project and team duplication, team export | Branch working files excluded |
| Branch access after grant revocation | Denied on the next request because permission is resolved per request |
| Branch access after Organization disable | Denied; branch rows are preserved |
| WebSocket file subscription | Unchanged; it authorizes the file id it subscribes to, so a revoked grant denies new subscriptions |

## Tests

`backend/test/backend_tests/rpc_logos_branches_test.clj` runs the real RPC
pipeline (schema, transaction wrapper, permission resolver) against isolated
PostgreSQL:

1. `standalone-branch-lifecycle` — Main row identity, source revision,
   ancestry, Main data and revision unchanged, working file in the same
   project, owner relation, listing order, read and switch, dashboard
   exclusion, and a native branch edit that leaves Main untouched.
2. `branch-authorization-and-forgery` — cross-Team denial for read, list,
   switch and create; reverse direction; branch working file rejected as a
   source; reserved and duplicate names; unknown branch id.
3. `organization-project-branch-authorization` — Team member without a grant
   denied; read-only grantee can read and switch but not create; edit grant
   can create; revocation denies on the next request; disabled Organization
   denies the owner while preserving the branch row.
4. `transaction-failure-leaves-no-partial-state` — a duplicate branch name
   fails after the working file insert and rolls back both the file row and
   the branch row.
5. `branch-copy-keeps-media-references-consistent` — the branch gets its own
   media relation with a new id pointing at the same storage object, and the
   file data references the new media id.
6. `feature-flag-off-denies-every-branch-command` — all four commands fail
   with `feature-disabled`.

### Pre-existing failures observed

Two unrelated failures reproduce on the base revision without this slice:

- `backend-tests.rpc-project-test/test-deletion` — `get-project-files` on a
  soft-deleted Project raises not-found in `projects/get-read-permissions`.
  Verified at base: 1 test, 13 assertions, 1 failure.
- `backend-tests.rpc-management-test/clone-template` and its audit variant —
  template clone returns an SSE error in this environment. Verified at base:
  1 test, 4 assertions, 2 failures.

`revoked-file-subscription-stops-delivery` failed once when several
namespaces ran in one JVM and passes alone (4 tests, 24 assertions); it is
cross-namespace state leakage, not a Branch regression.

## Remaining blockers and next step

Branch creation from a branch, Merge, conflict detection, Reviews, approvals,
semantic tags, pinned library versions and branch-aware asset lifecycle are
not implemented. `source_branch_id`, `source_revn` and `source_snapshot_id`
are the extension points for ancestry and merge bases. Branch working files
are native files, so a future merge can reuse the native update and snapshot
paths.

Next slice: **Branch ancestry and merge-base preparation** — allow
`create-logos-branch` from an active branch, record the parent chain, and add
a read-only merge-base query that compares `source_revn` and snapshot ids
without writing either side. Merge, review and UI Kit work stay out until
that ancestry contract is tested.
