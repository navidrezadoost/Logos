# P0-013A — Durable Merge History & Repeatable Merge

**State: P0-013A COMPLETE — DURABLE REPEATABLE MERGE VERIFIED.**
A successful non-Main merge now records a durable, auditable ledger row and a
recoverable source checkpoint. The next merge of the same directed pair uses
that checkpoint as its base instead of the fixed fork snapshot, so repeated
merges are safe. All of this is isolated: no live migration, deployment,
feature activation or push was done. Live PostgreSQL `5433` and the live
frontend were not started or touched. Live feature flags stay OFF.

## Runtime evidence

| Fact | Value |
|---|---|
| Base revision | `d7a088321c` (P0-013A changes on the working tree) |
| PostgreSQL | 18.6 on `127.0.0.1:5544` |
| Browser database | `penpot_p012e_browser`, ledger **177** after restart |
| Test database | `penpot_p012a_test`, ledger **177** |
| New migration | `0162-add-logos-branch-merge-ledger` (additive, isolated only) |
| Backend runtime | isolated `127.0.0.1:6073`, `:logos-branches` + Organization flags on, workers/SMTP/webhooks/REPLs off |
| Frontend runtime | isolated proxy `127.0.0.1:4479` (flag on) and `127.0.0.1:4480` (flags off) |
| Live runtime | `5433` not listening; no live write, migration or restart |
| Frontend compile | `shadow-cljs compile main` — 1202 files, 0 warnings |
| Formatting | `cljfmt 0.13.0 check` — all changed Clojure files formatted correctly |
| SCSS lint | not applicable — no SCSS changed in this slice |
| Lint | `clj-kondo` is not installed in this environment (unverified) |
| Backend Branch suite | `backend-tests.rpc-logos-branches-test` — 52 tests, 324 assertions, 0 failures |
| Related suites | `rpc-file-snapshot-test`, `rpc-file-test`, `file-change-retention-test` — 56 tests, 535 assertions, 0 failures |
| Browser suite | `logos-branch-workspace.spec.js` — 11 tests, 11 passed |

The `cljfmt` binary is not on `PATH`; formatting was verified by running the
cached `dev.weavejester/cljfmt 0.13.0` jar through the Clojure toolchain
against the repository `.cljfmt.edn`.

## The model and its invariants

The fixed fork snapshot is a valid merge base only for the first merge of a
pair. Once the source has been merged into the target, the fork snapshot no
longer represents the shared state, so using it again would re-apply old
changes and misclassify them as conflicts. A time-limited system snapshot or
a parsed snapshot label is not a durable audit record either.

The chosen model adds one additive table, `logos_branch_merge`, and one new
snapshot owner value, `merge`.

- **Ledger row per successful merge.** Each row records the lineage root
  (`file_id`), the directed source and target branches and working files, the
  exact pre-merge `source_revn`/`target_revn`/`base_revn`, the `base_kind`
  (`fork` or `merge`), the prior `base_merge_id` when the base came from an
  earlier merge, the `checkpoint_snapshot_id`, the resulting
  `new_target_revn`, the actor and the timestamp.
- **Durable source checkpoint.** Every merge stores a `file_change` row with
  `created_by = 'merge'` and no `deleted_at`. The native user/system
  retention window only collects `user`/`system` snapshots, so a merge
  checkpoint is never collected. It is loaded only through
  `fsnap/get-merge-checkpoint`, which refuses any row that is not
  `created_by = 'merge'` or that has a deletion date.
- **Directed history.** The next base is the latest ledger row for the exact
  `(file_id, source_branch_id, target_branch_id)` direction. The reverse
  direction has its own history and falls back to the fork base when it has
  none.
- **Atomic write.** The target file revision, the merge checkpoint, the
  system merge snapshot, the `file_change` audit row and the ledger row are
  written in one transaction. A failure leaves no partial ledger row, no
  orphaned checkpoint and no target mutation.
- **No-op safety.** An identical-only preview produces no ledger row and no
  checkpoint; it reports `no-op` and does not create a misleading revision.

## What changed

- **`backend/src/app/migrations/sql/0162-add-logos-branch-merge-ledger.sql`**
  (new) — the additive ledger table with foreign keys, a `base_kind` check, a
  revision check (`new_target_revn > target_revn`) and a distinct-branch
  check, plus pair, target and checkpoint indexes.
- **`backend/src/app/migrations.clj`** — registers `0162`; ledger becomes 177.
- **`backend/src/app/features/file_snapshots.clj`** — adds
  `get-merge-checkpoint` and its SQL (durable, `created_by = 'merge'`, no
  deletion date, returns `nil` on not-found) and adds `"merge"` to the
  snapshot `created-by` and create-params enums.
- **`backend/src/app/rpc/commands/logos_branches.clj`** — replaces the
  blanket `prior-merge?` block with `sql:latest-merge` / `latest-merge` and
  `load-durable-base`. The preview selects the fork base or the latest merge
  checkpoint, exposes `:base-kind` and `:merge-history-id`, and folds both
  into the digest. The merge command selects the base by `:base-kind`,
  creates the durable checkpoint and system snapshot, inserts the ledger row
  atomically and returns `:checkpoint-snapshot-id`. The non-ok status code is
  now built as `(keyword (str "merge-" status))`.
- **`backend/test/backend_tests/rpc_logos_branches_test.clj`** — replaces the
  old "repeat merge is blocked" test with seven tests: first and repeat
  merge, target-only preservation across repeats, repeat conflict blocking,
  reversed direction, survival of system-snapshot expiry, missing-checkpoint
  blocking and stale-preview rejection after a new merge.
- **`frontend/src/app/main/ui/workspace/branches.cljs`** — drops the
  `:merge-prior-merge` error mapping and the `:prior-merge?` blocker and
  shows the base kind (`Base: fork point` / `Base: last merge`).
- **`frontend/translations/en.po`** — removes `logos.branches.prior-merge`
  and adds `logos.branches.base-fork` and `logos.branches.base-merge`.
- **`frontend/playwright/ui/specs/logos-branch-workspace.spec.js`** — adds a
  repeated-merge browser test and makes the shared `openMerge` helper wait on
  the always-present base-kind line so the empty (nothing-to-merge) preview
  is handled.

## Acceptance

Backend (`rpc-logos-branches-test`, 52 tests / 324 assertions / 0 failures):

| Requirement | Test |
|---|---|
| First merge works | `merge-apply-source-only-and-target-only` |
| Repeated merge applies only new source changes | `durable-first-and-repeat-merge` |
| No-change repeat merge is a no-op | `merge-identical-is-noop`, `durable-first-and-repeat-merge` |
| Target-only changes survive successive merges | `repeat-merge-preserves-target-only-changes` |
| Genuine conflicts stay blocked | `repeat-merge-conflict-is-blocked` |
| Reversed direction is correct | `reversed-merge-direction-is-correct` |
| Nested/sibling ancestry picks no false base | `merge-preview-different-fork-revisions`, `merge-preview-same-branch-and-unrelated` |
| History survives system-snapshot cleanup | `repeat-merge-survives-system-snapshot-expiry` |
| Stale preview cannot be applied | `merge-stale-source-and-target`, `stale-preview-after-new-merge-is-rejected` |
| Concurrent edits/merges serialize | `merge-concurrent-update-rejected` |
| Revocation and disabled Organizations enforced | `merge-unauthorized-and-revocation` |
| Transaction rollback keeps consistency | `merge-truncated-preview-rejected`, `merge-conflict-rejected-without-writes` |
| Main merge prohibited | `merge-main-target-rejected` |
| Native revisions/collaboration compatible | `merge-native-revision-snapshot-audit` |
| Missing history blocks the merge | `missing-merge-checkpoint-blocks-the-merge` |

Browser (`logos-branch-workspace.spec.js`, 11/11 passed). The new test
`repeated merge uses durable history and applies only new changes` proves,
through the real UI and signed sessions:

1. The first merge shows `Base: fork point` and applies.
2. Reopening the pair shows `Base: last merge`, no blockers, and a
   `Nothing to merge` no-op.
3. After the source advances, the pair still shows `Base: last merge`, the
   new source-only change is listed, and the merge applies only that change
   (`First change` → `Second change`).

The isolated browser database ended with 8 `logos_branch_merge` rows and 8
`created_by = 'merge'` checkpoints from the suite runs.

## Findings

- **Repeated merge.** The fixed fork base is no longer used after a merge;
  the durable checkpoint is. This removes the old `prior-merge?` block for
  the proven safe case while keeping conflict, unsupported, truncated and
  missing-history rejection unchanged.
- **Reversed direction.** The reverse pair has no ledger history, so it
  correctly falls back to the fork base. The test confirms the result.
- **Retention.** Merge checkpoints (`created_by = 'merge'`, no `deleted_at`)
  are permanent and outside the retention window. System merge snapshots
  (`created_by = 'system'`) keep the native 7-day window; the ledger does not
  depend on them.
- **Expiry.** `repeat-merge-survives-system-snapshot-expiry` marks the system
  merge snapshot deleted and confirms the next merge still resolves its base
  from the durable checkpoint.

## Boundaries respected

- No live migration, deployment, feature activation or push.
- No new backup cycle and no destructive cleanup.
- No Merge into Main, Review, Approval, UI Kit, Design System or AI work.
- Unrelated staged architecture documents and Aurora changes were not
  touched.

## Remaining before enabling Organization Project creation / live merge

This slice covers non-Main Branch merges only. Merge into Main, Review and
Approval remain out of scope and still block a full review workflow. Live
feature flags stay OFF until a separate activation decision.
