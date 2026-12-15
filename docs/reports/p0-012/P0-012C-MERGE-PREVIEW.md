# P0-012C — Read-only three-way merge preview

**State: P0-012C COMPLETE — THREE-WAY MERGE PREVIEW VERIFIED.**
Branch comparison now runs a deterministic, read-only three-way diff between
two related native File-scoped Branches against their durable merge base. It
distinguishes source-only, target-only, identical, compatible, conflicting
and unsupported changes without writing any File, Branch, Snapshot, Library
or Media row. Everything stays behind the `:logos-branches` flag, which is
OFF by default. No live migration, deployment, feature activation or push
was done. Live PostgreSQL `5433` and the live frontend were not started or
touched.

## Runtime evidence

| Fact | Value |
|---|---|
| Base revision | `e99aa98bf1` |
| PostgreSQL | 18.6 on `127.0.0.1:5544`, database `penpot_p012a_test` |
| Migration ledger | 176; `0161-add-logos-branch-tables` applied to the isolated database only |
| New migration | none — the preview reuses `file_change` and `file_data` |
| Feature flag | `:logos-branches`, absent from `flags/default`, denied by every command while off |
| Live runtime | `5433` not listening; no live write, migration or restart |
| Formatting | `cljfmt 0.13.0 check` — all three changed files formatted correctly |
| Lint | `clj-kondo` is not installed in this environment; `pnpm run lint:clj` exits 127 (unverified) |
| Branch suite | `backend-tests.rpc-logos-branches-test` — 32 tests, 213 assertions, 0 failures |
| Affected suites | file, team, logos organizations, organization project permissions, organization owner permissions, file snapshot — 137 tests, 1067 assertions, 0 failures |

The `cljfmt` binary is missing, so formatting was verified by running the
cached `dev.weavejester/cljfmt 0.13.0` jar through the Clojure toolchain
against the repository `.cljfmt.edn`.

## 1. Merge-base correctness

The P0-012B resolver is kept, and its assumptions are now exercised by the
preview tests:

- **Nested ancestry** — Main → A → B. The common ancestor is A and the fork
  is B, so the base is A's state when B forked, not A's current state. The
  test loads the base snapshot and asserts the shared object still has the
  fork values (`x = 0`, `y = 0`) while A's working file has advanced.
- **Sibling branches** — A and B both forked from Main. The common ancestor
  is Main and the fork is the earlier child.
- **Ancestor to descendant** — comparing A with B where B forked from A
  resolves to A's fork snapshot for B.
- **Different fork revisions** — Main advances between A's fork and B's fork.
  The resolver picks the lower `source_revn` (A's fork), so the base is the
  older shared state and B's post-fork Main change shows as target-only. A
  test pins `:base-revn` to A's `source_revn` to catch a resolver that picks
  the newer fork.

The selected snapshot is the actual shared state because `select-fork` picks
the child of the common ancestor with the lower source revision, and the
parent working-file history is linear.

## 2. Snapshot consistency and retention

**Consistency under concurrent edits.** `create-logos-branch` now takes the
same advisory lock (`db/xact-lock!` on the source file id) that `update-file`
takes, then decodes the source once and uses that single decoded map for the
fork snapshot, the copied working file and the recorded `source_revn`. Before
this change `source_revn` came from a separate row read, so a concurrent edit
between the row read and the decode could make the recorded revision disagree
with the snapshot payload. A test asserts that `source_revn`, the fork
snapshot revision and the copied working-file revision all agree.

**Retention.** A fork snapshot is a `file_change` row with `created_by =
'branch'`, a label, and no `deleted_at`. Both garbage-collection queries
select only rows with `deleted_at IS NOT NULL AND deleted_at <= now()`, so a
fork snapshot is never selected. Storage objects are only marked for deletion
when their `file_data` row is removed, so the payload is never collected
while the branch exists. A test runs both GC selection predicates against a
fork snapshot id and asserts neither selects it, then loads and decodes the
payload. This checks the retention contract directly instead of relying on
`deleted_at IS NULL` alone.

No new persistence structure was introduced. When the recorded payload is
gone, the preview returns `missing-history`.

## 3. Three-way comparison

The engine loads three decoded files:

- **B** — the durable fork snapshot (`fsnap/get-branch-snapshot`).
- **S** — the source branch working file (`bfc/get-file`, `:migrate? false`,
  `:realize? true`).
- **T** — the target branch working file (same).

It compares stable identities, not the whole JSON document:

- **Pages** — existence and name. Other page attributes are reported as
  unsupported.
- **Objects** — existence plus per-attribute comparison. Object additions,
  deletions and property changes are classified independently.
- **References** — component, variant, token and plugin attributes, and any
  fill, stroke, shadow or blur value that carries a library or token
  reference, are reported as unsupported and never mergeable.
- **File data** — components, colors, typographies, tokens and options
  outside pages are reported as unsupported when they differ.

Per-attribute classification:

| Base → Source | Base → Target | Class |
|---|---|---|
| unchanged | unchanged | none |
| changed | unchanged | source-only |
| unchanged | changed | target-only |
| changed | changed to the same value | identical |
| changed | changed to different values | conflict |

Object-level rollup: any conflicting attribute makes the object a conflict;
otherwise an unsupported attribute makes it unsupported; otherwise both sides
changing the same keys to the same values is identical, one side changing is
source-only or target-only, and disjoint changes are compatible. Delete
versus edit and simultaneous different additions are conflicts. `:touched`
is ignored because it is internal bookkeeping.

## 4. Read-only RPC

`get-logos-branch-merge-preview` takes `source-branch-id` and
`target-branch-id`. It is feature-gated, authenticated, and requires read
permission on both lineage roots. A caller without access gets not-found, the
same answer as a missing branch, so the command cannot probe existence.

Response statuses mirror the merge-base query: `ok`, `same-branch`,
`unrelated`, `missing-history`, `inactive`, `unavailable`. The `ok` response
includes source and target file ids, the exact `source-revn`, `target-revn`
and `base-revn` compared, the merge-base file and snapshot ids, the common
ancestor and fork branch ids, a summary count per class, a bounded list of
change entries and a `truncated?` flag (500 entries, 100 keys per entry).

The command runs under `db/run!` with no transaction and never writes.
`bfc/get-file` is called with `:migrate? false` so a pending migration cannot
write either. A test fingerprints `file`, `logos_branch`, `file_change`,
`file_data` and `file_media_object` before and after a preview and asserts
they are identical.

## 5. Deterministic results

Change entries are sorted by scope, page id, object id, key and class, and
key lists are sorted and bounded. Repeated requests against unchanged
revisions return equal results (asserted). Each response names the exact
revisions compared, so a branch change makes an earlier preview stale; a test
changes the source branch and asserts the new preview reports a different
source revision and different content.

## Route coverage

| Route | Enforcement |
|---|---|
| `get-logos-branch-merge-preview` | `:logos-branches` flag; read permission on both lineage roots; not-found on denial |
| Merge-base resolution inside the preview | Reuses `ancestry-chain`, `common-ancestor`, `select-fork`, `fork-content-available?` |
| File loads | `bfc/get-file` with `:migrate? false`; no write |
| Fork snapshot load | `fsnap/get-branch-snapshot`; read-only, `created_by = 'branch'` only |

## Tests

`backend/test/backend_tests/rpc_logos_branches_test.clj` runs the real RPC
pipeline against isolated PostgreSQL. New P0-012C tests:

1. `merge-preview-source-and-target-only` — one-sided addition in both
   directions and the exact revisions compared.
2. `merge-preview-identical-change` — same property change and same addition
   on both sides.
3. `merge-preview-independent-property-changes` — source changes `:x`, target
   changes `:name`; compatible.
4. `merge-preview-conflicting-change` — both change `:x` differently.
5. `merge-preview-delete-edit-conflict` — delete versus edit.
6. `merge-preview-nested-ancestry-and-base` — Main → A → B; the base is A's
   fork state, and A's post-fork `:x` plus B's `:y` are compatible.
7. `merge-preview-deterministic-and-stale` — equal repeated results and a
   stale preview after a branch change.
8. `merge-preview-missing-history` — removed payload yields `missing-history`.
9. `merge-preview-inactive` — archived branch yields `inactive`.
10. `merge-preview-unsupported-page-attribute` — page background change is
    unsupported.
11. `merge-preview-unsupported-shape-reference` — `:applied-tokens` change is
    unsupported.
12. `merge-preview-no-mutation` — no database rows change.
13. `merge-preview-unauthorized-and-revocation` — team member denied, project
    grant allowed, revocation denied, outsider denied.
14. `merge-preview-different-fork-revisions` — the older fork is the base.
15. `merge-preview-same-branch-and-unrelated` — `same-branch` and `unrelated`.
16. `branch-create-records-consistent-source-revision` — source revision,
    fork snapshot and working file agree.
17. `fork-snapshot-retention-survives-gc-selection` — neither GC query
    selects the fork snapshot and the payload still loads.

### Pre-existing failures observed

These reproduce on the base revision without this slice and are unrelated to
P0-012C:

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

Merge, conflict resolution, Reviews, approvals, Branch UI, UI Kit and Design
System remain out of scope. The preview is read-only and reports conflicts
and unsupported changes; it does not choose a resolution.

Next slice: **Branch merge apply** — take an approved preview (pinned to its
source and target revisions), apply the compatible and identical changes to
the target working file through the native update path, refuse stale
previews and conflicts, and record an auditable merge snapshot. Reviews and
approval gates stay out until the apply contract is tested.
