# P0-012D — Safe native Branch merge apply

**State: P0-012D COMPLETE — SAFE NON-MAIN MERGE APPLY VERIFIED.**
A Source Branch can now apply its supported changes to a non-Main Target
Branch through the native File update and revision path, atomically and
read-only on the Source. The merge recomputes the authoritative preview
under lock, refuses a stale, conflicting, unsupported, truncated or
missing-history preview, and records a native revision, snapshot and audit
event. Merging into Main is rejected. Everything stays behind the
`:logos-branches` flag, OFF by default. No live migration, deployment,
feature activation or push was done. Live PostgreSQL `5433` and the live
frontend were not started or touched.

## Runtime evidence

| Fact | Value |
|---|---|
| Base revision | `9a424d51a5` |
| PostgreSQL | 18.6 on `127.0.0.1:5544`, database `penpot_p012a_test` |
| Migration ledger | 176; `0161-add-logos-branch-tables` applied to the isolated database only |
| New migration | none — the merge reuses `file`, `file_change`, `file_data` and `file_media_object` |
| Feature flag | `:logos-branches`, absent from `flags/default`, denied by every command while off |
| Live runtime | `5433` not listening; no live write, migration or restart |
| Formatting | `cljfmt 0.13.0 check` — both changed files formatted correctly |
| Lint | `clj-kondo` is not installed in this environment; `pnpm run lint:clj` reports no such script (unverified) |
| Branch suite | `backend-tests.rpc-logos-branches-test` — 45 tests, 272 assertions, 0 failures |
| Affected suites | file, file snapshot, team, logos organizations, organization project permissions, organization owner permissions — 137 tests, 1067 assertions, 0 failures |
| Extra affected suites | file security, file update repair — 22 tests, 150 assertions, 0 failures |

The `cljfmt` binary is missing, so formatting was verified by running the
cached `dev.weavejester/cljfmt 0.13.0` jar through the Clojure toolchain
against the repository `.cljfmt.edn`.

## Preview corrections needed for apply

The P0-012C preview is the authoritative classifier, so the merge trusts it.
Two defects in that classifier would have blocked every real merge, and both
are fixed here with tests:

- **`:shapes` was compared as a raw vector.** `:shapes` is derived from child
  existence, so two independent child additions on each side looked like a
  conflict. It is now excluded from attribute comparison and handled through
  add/del object changes. A pure reorder of shared children is reported as
  unsupported (or conflict when both sides reorder), because applying a
  reorder is not in the supported subset.
- **`:id` was compared as content.** Each branch working file has its own
  file `:id`, so it always differed between branches and was reported as
  unsupported, blocking all merges. It is now in `ignored-file-data-keys`.

## 1. Merge authorization

`merge-logos-branch` is feature-gated and authenticated. It requires read
permission on the Source lineage root and edit permission on the Target
lineage root. These go through the native permission functions, so an
Organization Project grant and the active Organization status are resolved
the same way as `get-file` and `update-file`. A denial is not-found, so the
command cannot probe existence.

The command rejects, with distinct codes:

- `:merge-target-is-main` — the Target branch is Main.
- `:merge-inactive` — either branch is not active (rechecked under lock).
- `:merge-same-branch` — Source and Target are the same branch.
- `:merge-unrelated` — the branches belong to different files.
- `:object-not-found` — deleted branch, deleted working file, or missing
  permission.

There is no bypass parameter for Main.

## 2. Preview-based execution

The client submits `source-branch-id`, `target-branch-id`, the exact
`source-revn`, `target-revn`, `base-revn` it previewed, and the
`preview-digest`. The preview result now carries `:digest`, a SHA-256 over
the compared branch ids, file ids, the three revisions, the merge-base
snapshot and ancestor ids, the summary, the sorted change entries and the
`truncated?` flag. A different plan or a newer revision yields a new digest.

Under the command's transaction:

1. Take `db/xact-lock!` on both working file ids in sorted order. This is the
   same lock `update-file` takes, so a concurrent native edit serializes
   against the merge.
2. Recheck the branch lifecycle under lock.
3. Recompute the authoritative preview with the shared `preview-result`,
   which is read-only and permission checked.
4. Compare the submitted revisions and digest against the recomputed preview
   and reject `:merge-preview-stale` on any mismatch.
5. Apply the recomputed plan. The client never supplies File mutations; the
   only client input is the preview context it is applying.

The preview command and the merge command share `preview-result`, so the
plan the merge applies is exactly the plan the preview reported.

## 3. Strict merge eligibility

The merge rejects without modifying the Target when:

- The preview is stale (`:merge-preview-stale`).
- The preview is truncated, including a bounded key list that hit its cap
  (`:merge-preview-truncated`).
- Any conflict exists (`:merge-preview-conflict`).
- Any unsupported change exists (`:merge-preview-unsupported`).
- Historical merge-base content is missing (`:merge-missing-history`, via
  the preview status).
- Either branch is inactive (`:merge-inactive`).
- The merged file fails schema or referential validation
  (`:merge-invalid-result`).

No unsupported change is silently skipped. A no-op plan (only identical or
target-only changes) returns `status "no-op"` and writes nothing.

## 4. Native merge application

`merge-ops` translates the preview classification into native changes:

- `:add-page` for source-only page additions, `:mod-page` for renames,
  `:del-page` for source-only page deletions.
- `:mod-obj` with one `:set` per source-changed key, for source-only and
  compatible modifications. Only keys that actually differ between base and
  source are applied, so a compatible entry never carries the target's own
  change.
- `:add-obj` for source-only additions, sorted ancestors-first by object
  depth so parent ids resolve.
- `:del-obj` for source-only deletions.

Identical and target-only entries are no-ops, so target-only changes are
preserved. The Target is never overwritten with the full Source document.
Changes are applied with `cpc/process-changes`, and media references are
reconciled through `bfc/update-media-references!`, exactly like
`update-file`. The merged file is validated with `validate-file-schema!` and
`validate-file-affected!` against the resolved file libraries before any row
is written.

## 5. Atomicity and history

The whole merge runs in one `db/transaction`. On a real change it:

- Creates a retained native snapshot with `fsnap/create!` (`created-by
  "system"`, label `branch/merge/<merge-id>/s=..t=..b=..`).
- Inserts a native `file-change` row at the new revision with the encoded
  changes, so the change is part of native File history.
- Persists the merged file with `fu/persist-file!`, incrementing the native
  revision by one.
- Publishes the native `:file-change` message on the target file topic, so
  collaboration notifications match a normal `update-file`.
- Records audit props: merge id, source and target branch and file ids,
  compared revisions, merge-base snapshot id, merge snapshot id, new target
  revision and project id.

The Source working file is never written. A no-op merge creates no revision,
no snapshot and no xlog row. Any thrown error rolls the transaction back, so
there is no partial Target mutation and no orphaned snapshot or storage row.

## Route coverage

| Route | Enforcement |
|---|---|
| `get-logos-branch-merge-preview` | `:logos-branches` flag; read permission on both lineage roots; not-found on denial; read-only |
| `merge-logos-branch` | `:logos-branches` flag; read on Source root, edit on Target root; not-found on denial; Main-target rejected; stale/truncated/conflict/unsupported/missing-history rejected; advisory lock on both working files; transactional |
| Source file load | `bfc/get-file` `:migrate? false`; never written |
| Target file write | `cpc/process-changes` + `bfc/update-media-references!` + `fu/persist-file!`; validated before write |
| Merge snapshot | `fsnap/create!` `created-by "system"`, retained |
| Collaboration | native `:file-change` msgbus publish on the target topic |

## Tests

`backend/test/backend_tests/rpc_logos_branches_test.clj` runs the real RPC
pipeline against isolated PostgreSQL. New P0-012D tests:

1. `merge-apply-source-only-and-target-only` — source addition applied,
   target addition preserved, source untouched, result readable through
   `get-file`, revision increments by one.
2. `merge-compatible-independent-changes` — source `:x`, target `:name`;
   both survive.
3. `merge-identical-is-noop` — identical change and addition; `status
   "no-op"`, no revision, no rows change.
4. `merge-conflict-rejected-without-writes` — `:merge-preview-conflict`, no
   writes.
5. `merge-unsupported-rejected` — page background change;
   `:merge-preview-unsupported`, no writes.
6. `merge-truncated-preview-rejected` — 501 additions; `truncated?` true,
   `:merge-preview-truncated`, no writes.
7. `merge-stale-source-and-target` — source and target advance after preview;
   `:merge-preview-stale`, no writes.
8. `merge-concurrent-update-rejected` — concurrent native target edit;
   `:merge-preview-stale`, no writes.
9. `merge-unauthorized-and-revocation` — team member denied, read-only grant
   can preview but not merge, edit grant can merge, revocation denies the
   next merge, disabled Organization denies everyone.
10. `merge-main-target-rejected` — preview is ok, merge is
    `:merge-target-is-main`.
11. `merge-native-revision-snapshot-audit` — revision increments by one,
    change xlog at the new revision, retained `system` snapshot with the
    merged content, label records source and target ids.
12. `merge-deletion-and-page-changes` — source object deletion and page
    addition applied.
13. `merge-standalone-file-behavior-preserved` — native `update-file` and
    `get-file` on a standalone file still work.

### Pre-existing failures observed

These reproduce on the base revision without this slice and are unrelated to
P0-012D:

- `backend-tests.rpc-project-test/test-deletion` — `get-project-files` on a
  soft-deleted Project raises not-found in `projects/get-read-permissions`.
- `backend-tests.rpc-management-test/clone-template` (and its audit variant)
  — template clone returns an SSE error in this environment.

Two more failures are test-fixture artifacts, not regressions:

- `backend-tests.rpc-organization-project-http-test/isolated-runtime-identity`
  asserts a frozen ledger of 175 and migration `0160`; migration `0161` was
  added by P0-012A.
- `backend-tests.rpc-organization-project-isolated-test` runs zero
  assertions unless `LOGOS_P0011B_ISOLATED_JDBC_URL` is set.

## Remaining blockers and next step

This slice applies only the proven supported subset and only into a non-Main
Target. Merge into Main, conflict resolution, Reviews, approvals, Branch UI,
UI Kit and Design System remain out of scope. The merge requires a fresh
preview; there is no UI to drive it yet, so the next slices are:

- **Merge into Main** — a separate decision with its own target-protection
  and approval rules; not added here.
- **Review and approval gate** — block a merge until an approved preview
  exists.
- **Branch UI** — drive preview and merge from the workspace.
