# P0-012B — Branch ancestry and durable merge base

**State: P0-012B COMPLETE — BRANCH ANCESTRY & MERGE BASE VERIFIED.**
Branch creation now accepts an authorized active Branch as its source, every
branch records a durable fork-point snapshot, and a read-only merge-base
query resolves the common ancestor and fork context. All work stays behind
the `:logos-branches` flag, which is OFF by default. No live migration,
deployment, feature activation or push was done. Live PostgreSQL `5433` and
the live frontend were not started or touched.

## Runtime evidence

| Fact | Value |
|---|---|
| Base revision | `2cd310d4c2` |
| PostgreSQL | 18.6 on `127.0.0.1:5544`, database `penpot_p012a_test` |
| Migration ledger | 176; `0161-add-logos-branch-tables` applied to the isolated database only |
| New migration | none — P0-012B reuses `file_change` and `file_data` |
| Feature flag | `:logos-branches`, absent from `flags/default`, denied by every command while off |
| Live runtime | `5433` not listening; no live write, migration or restart |
| Formatting | `cljfmt 0.13.0 check` — all three changed files formatted correctly |
| Lint | `clj-kondo` is not installed in this environment; `pnpm run lint:clj` exits 127 (unverified) |
| Branch suite | `backend-tests.rpc-logos-branches-test` — 15 tests, 151 assertions, 0 failures |
| Affected suites | file, team, logos organizations, organization project permissions, organization owner permissions, file snapshot — 137 tests, 1067 assertions, 0 failures |

The `cljfmt` binary is missing, so formatting was verified by running the
cached `dev.weavejester/cljfmt 0.13.0` jar through the Clojure toolchain
against the repository `.cljfmt.edn`.

## 1. Branch ancestry

`create-logos-branch` now takes an optional `:source-branch-id`. The
`source-snapshot-id` parameter was removed: a client can no longer supply a
snapshot identity, and the server generates the fork snapshot itself.

| Case | Source file | Parent recorded in `source_branch_id` | Lineage root `file_id` |
|---|---|---|---|
| Main → Branch | source file id | source file id (Main identity) | source file id |
| Branch A → Branch B | A's working file id | A's branch id | source file id |

Rules enforced in `resolve-branch-source` and `ancestry-chain`:

- The parent must exist and belong to the same lineage root (`file_id`); a
  cross-lineage or cross-Project `source-branch-id` resolves to not-found.
- An archived parent raises `:branch-archived`.
- A missing parent raises `:branch-ancestry-invalid`; a cycle raises
  `:branch-ancestry-cycle`; depth is capped at 1000.
- A branch working file passed as `file-id` without `source-branch-id` is
  still rejected, so Main-to-Branch behavior is unchanged.
- `source_revn` records the exact parent working-file revision at fork time.

## 2. Durable fork point

Every branch records a fork snapshot with the native snapshot primitives
(`app.features.file-snapshots/create!`) against the decoded source file:

- `created_by = "branch"`, `label = "branch/fork/<branch-id>"`.
- No `deleted_at`, so it is never collected by the system-snapshot retention
  window and never listed as a user or system version.
- The snapshot RPCs (`get-file-snapshot`, `update-file-snapshot`,
  `delete-file-snapshot`, `lock-file-snapshot`) apply a `created_by` filter
  that excludes `"branch"`, so the row is invisible to them and cannot be
  updated, locked or deleted through the API.

`created_by` was extended to accept `"branch"` in the `Snapshot` and
`SnapshotCreateParams` schemas. No new table or column was added.

The fork snapshot is written inside the create transaction before the branch
row. A failed branch insert (for example a duplicate name) rolls back the
snapshot payload as well, so no orphan `file_change` or `file_data` row is
left behind.

## 3. Read-only merge base

`get-logos-branch-merge-base` takes `branch-a-id` and `branch-b-id` and
returns one of:

| Status | Meaning |
|---|---|
| `ok` | Related branches with a recoverable common ancestor |
| `same-branch` | Both ids are the same branch |
| `unrelated` | Different lineage roots, or no shared ancestor |
| `missing-history` | The fork snapshot payload is gone or soft-deleted |
| `inactive` | At least one branch is archived; `inactive-branch-id` names it |
| `unavailable` | Missing branch, deleted source/working file, or no read access |

The query is read-only. It resolves the nearest common ancestor from the
ancestry chains, picks the child of that ancestor with the lower
`source_revn` (the parent revision history is linear), and reports the
ancestor working file id, the fork snapshot id and the fork revision. A
caller without read access gets `unavailable`, the same answer as a missing
branch, so the query cannot probe branch existence. `missing-history` is
returned when the recorded snapshot row, its payload, or the revision match
is absent; the query never invents a merge base.

## 4. Native File authorization

Branch working files are native files, so `get-file`, `update-file`, asset
and thumbnail routes resolve the same File permission as any other file. For
an Organization Project that is the explicit Project grant; Team membership
alone never grants it. Revocation is evaluated per request and per
subscription delivery.

Verified against an Organization-scoped branch working file:

- read-only grant can `get-file` and `get-file-object-thumbnails` but cannot
  `update-file`;
- edit grant can `update-file`;
- revoking the grant denies `get-file`, `update-file` and thumbnails on the
  next request;
- disabling the Organization denies even the owner, without deleting rows;
- a WebSocket `subscribe-file` stops delivering and drops its subscription
  after the grant is revoked;
- standalone branch working files keep native permissions.

No working-file owner relation grants access after the caller loses the
lineage-root grant: the branch working file lives in the same Project, so
`get-project-for-file` resolves the Organization Project grant and the
owner relation is not consulted for Organization content. No fix was needed.

## Route coverage

| Route | Enforcement |
|---|---|
| `create-logos-branch` (Main or Branch source) | Edit permission on the parent working file (or source file for Main); ancestry validated |
| `get-logos-branches`, `get-logos-branch`, `switch-logos-branch` | Read permission on the lineage root |
| `get-logos-branch-merge-base` | Read permission on both lineage roots; unauthorized returns `unavailable` |
| Native `get-file`, `update-file` on a branch working file | Existing File permission resolver; Organization Projects require the Project grant |
| `get-file-object-thumbnails`, media routes | Existing File read permission on the branch working file |
| WebSocket `subscribe-file` | Re-checks read permission on every delivery |
| Organization disable | Denies content access; branch rows and fork snapshots preserved |

## Tests

`backend/test/backend_tests/rpc_logos_branches_test.clj` runs the real RPC
pipeline against isolated PostgreSQL. New P0-012B tests:

1. `branch-ancestry-from-another-branch` — Main → A → B, siblings from Main
   and from A, parent id and lineage root, source revision, independent
   working files, listing order, traceable chain.
2. `branch-source-revision-advances-with-parent` — a branch created after the
   parent advances records the new `source_revn`.
3. `durable-fork-point-is-immutable` — fork snapshot `created_by = "branch"`,
   label, no deletion date, payload present, unchanged after Main advances,
   and invisible to the snapshot RPCs.
4. `merge-base-resolution` — `ok`, `same-branch`, symmetric, sibling ancestor,
   `unrelated`, `inactive`, and `unavailable` for an outsider.
5. `merge-base-missing-history` — deleted and soft-deleted payloads yield
   `missing-history`.
6. `ancestry-forgery-and-cycles` — cross-lineage and unknown parents,
   archived parent, and a forged cycle.
7. `ancestry-cross-organization-isolation` — cross-Organization source,
   read and merge-base are denied or `unavailable`.
8. `branch-working-file-native-authorization` — read/edit grant, revocation,
   assets, disabled Organization, standalone compatibility.
9. `branch-working-file-subscription-revocation` — WebSocket delivery stops
   after revocation.

The existing `transaction-failure-leaves-no-partial-state` was extended to
assert that a failed creation leaves no extra `file_change` or `file_data`
snapshot row. The six P0-012A tests still pass unchanged.

### Pre-existing failures observed

These reproduce on the base revision without this slice and are unrelated to
P0-012B:

- `backend-tests.rpc-project-test/test-deletion` — `get-project-files` on a
  soft-deleted Project raises not-found in `projects/get-read-permissions`.
- `backend-tests.rpc-management-test/clone-template` (and its audit variant)
  — template clone returns an SSE error in this environment.

Two more failures are test-fixture artifacts, not regressions:

- `backend-tests.rpc-organization-project-http-test/isolated-runtime-identity`
  asserts a frozen ledger of 175 and migration `0160`. Migration `0161` was
  added by P0-012A, so the assertion fails on any database at the current
  head. The test is a point-in-time P0-011C acceptance check.
- `backend-tests.rpc-organization-project-isolated-test` runs zero
  assertions unless `LOGOS_P0011B_ISOLATED_JDBC_URL` points at the isolated
  restore database; without it, both tests report "ran without assertions".

## Remaining blockers and next step

Merge, conflict resolution, Reviews, approvals, Branch UI, UI Kit and Design
System remain out of scope. The merge-base query returns the ancestor working
file, fork snapshot and fork revision; a future three-way merge can load the
fork snapshot payload and diff it against both branch working files through
the native file and snapshot paths.

Next slice: **Branch merge preview** — load the recorded merge-base snapshot
and both branch working files, compute a read-only three-way diff, and report
conflicts without writing either branch. Reviews and approval gates stay out
until the merge preview contract is tested.
