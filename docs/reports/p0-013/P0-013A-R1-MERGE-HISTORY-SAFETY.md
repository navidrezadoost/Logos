# P0-013A-R1 — Merge History Safety & Integration Cursor

**State: P0-013A-R1 COMPLETE — MERGE HISTORY EDGE CASES VERIFIED.**
Two merge-history invariants are now enforced. Reverse merges resolve their
base from the pair's last shared checkpoint, so an intentional revert is a
target-only change and is never overwritten. An identical/no-op merge records
a durable integration acknowledgement, so advancing the source afterwards no
longer produces a false conflict. A three-branch history whose base cannot be
proven is blocked instead of falling back to a stale fork snapshot. All work
is isolated: no live migration, deployment, activation or push. Live
PostgreSQL `5433` and the live frontend were not touched. Live feature flags
stay OFF.

## Runtime evidence

| Fact | Value |
|---|---|
| Base revision | `e305c01f26` (P0-013A-R1 changes on the working tree) |
| PostgreSQL | 18.6 on `127.0.0.1:5544` |
| Browser database | `penpot_p012e_browser`, ledger **178** |
| Test database | `penpot_p012a_test`, ledger **178** |
| New migration | `0163-add-logos-branch-merge-kind` (additive, isolated only) |
| Backend runtime | isolated `127.0.0.1:6073`, `:logos-branches` + Organization flags on, workers/SMTP/webhooks/REPLs off |
| Frontend runtime | isolated proxy `127.0.0.1:4479` (flag on) and `127.0.0.1:4480` (flags off) |
| Live runtime | `5433` not listening; no live write, migration or restart |
| Frontend compile | `shadow-cljs compile main` — 1202 files, 0 warnings |
| Formatting | `cljfmt 0.13.0 check` — all changed Clojure files formatted correctly |
| Lint | `clj-kondo` is not installed in this environment (unverified) |
| Backend Branch suite | `backend-tests.rpc-logos-branches-test` — 55 tests, 359 assertions, 0 failures |
| Related suites | `rpc-file-snapshot-test`, `rpc-file-test`, `file-change-retention-test` — 56 tests, 535 assertions, 0 failures |
| Browser suite | `logos-branch-workspace.spec.js` — 13 tests, 13 passed |

The isolated browser database ended with 23 `logos_branch_merge` rows (19
`content`, 4 `no-op`) and 23 `created_by = 'merge'` checkpoints.

## 1. Reverse-direction safety

Reproduced the exact scenario (fork A/B at `x=1`, A→`x=2`, merge A→B, revert
A→`x=1`, then B→A). The old code used the fork base for the reverse merge
because the reverse ledger was empty. With base `x=1`, `x=2` on B looked like
a source-only change and would have overwritten A's revert.

The fix resolves the base from the pair's most recent merge **in either
direction** (`sql:latest-pair-merge`). That checkpoint is the pair's last
shared state, so for the reverse merge the base is A at `x=2`. A's revert is
then a target-only change against that base, the source has no change, and the
merge is a no-op. A keeps `x=1`; B keeps `x=2`. This is proven by
`reverse-merge-after-revert-preserves-the-revert` and the browser test
`reverse merge after a revert preserves the revert`.

The same checkpoint base also makes an ordinary reverse merge correct: the
existing `reversed-merge-direction-is-correct` now reports `base-kind
"merge"` and still brings only the other branch's change.

## 2. No-op integration cursor

Reproduced the false-conflict scenario (fork A/B at `x=1`, both to `x=2`,
merge A→B as a no-op, advance A to `x=3`, preview A→B). The old code recorded
nothing for the no-op, so the next preview fell back to the fork base and saw
`x=1→2` on B (target-only) versus `x=1→3` on A (source-only) as a conflict.

The fix adds a durable acknowledgement for an identical/no-op merge:

- **Schema decision.** Migration `0163` adds a `kind` column
  (`content` | `no-op`) to `logos_branch_merge` and relaxes the revision check
  so a `no-op` row keeps `new_target_revn = target_revn` while a `content`
  row still requires `new_target_revn > target_revn`. A separate table was
  unnecessary: the existing row already carries the source/target identities,
  revisions, base and checkpoint.
- **Checkpoint, not a revision.** The acknowledgement stores a
  `created_by = 'merge'` checkpoint of the source state and inserts the
  `no-op` ledger row in the same transaction. The target file revision is
  never bumped and no target `file_change` row is written.
- **Cursor.** The next preview uses the acknowledgement checkpoint as its
  base, so `x=3` on A is a plain source-only change and merges cleanly.

The three states are distinct:

| Situation | Ledger row | Target revision |
|---|---|---|
| Successful content merge | `kind = 'content'` | advanced |
| Identical/no-op merge | `kind = 'no-op'` + checkpoint | unchanged |
| True no-change retry | none | unchanged |

Stale detection still works: the acknowledgement changes the base, so the
preview digest changes and a preview captured before the acknowledgement is
rejected as stale. A fresh retry shows no changes and records nothing, so
retries never add duplicate acknowledgements. Proven by
`noop-acknowledgement-advances-the-integration-cursor` and the browser test
`no-op acknowledgement advances the integration cursor`.

## 3. Safety beyond the proven topology

When a pair has no direct merge history, the fork snapshot is used only if it
is still the pair's common ancestor. If both branches have merge history with
other branches, the correct base cannot be proven from the ledger, so the
preview returns `unsafe-base` and the merge is rejected with
`:merge-unsafe-base` before any mutation. This avoids the case where a
three-branch chain moved the shared state and a fork-base merge would silently
overwrite a revert. Proven by
`three-branch-history-blocks-an-unprovable-base`. The Workspace shows the
`logos.branches.preview-unsafe-base` / `merge-unsafe-base` messages.

The already-proven repeated same-direction merge behavior is preserved: a
pair's latest merge is still the same-direction merge in those tests, so their
checkpoint chain is unchanged.

## 4. Workspace fix

While adding browser coverage, the merge dialog had a real selection race:
setting the source to the current target left the target's controlled state
pointing at an option the select no longer offered, so the preview stayed on
the old direction. `on-source-change` now resets the target to another valid
candidate when the new source equals the current target. This is a small
correctness fix; the dialog layout is unchanged.

## Acceptance

Backend (`rpc-logos-branches-test`, 55 tests / 359 assertions / 0 failures):

| Requirement | Test |
|---|---|
| Reverse merge after a prior merge | `reversed-merge-direction-is-correct` |
| Reverse merge after an intentional revert | `reverse-merge-after-revert-preserves-the-revert` |
| No-op acknowledgement then source advance | `noop-acknowledgement-advances-the-integration-cursor` |
| No-change retry and stale retry | `noop-acknowledgement-advances-the-integration-cursor`, `durable-first-and-repeat-merge` |
| Target-only preservation | `repeat-merge-preserves-target-only-changes` |
| Normal repeated directed merges | `durable-first-and-repeat-merge` |
| Stale and concurrent requests | `merge-stale-source-and-target`, `merge-concurrent-update-rejected`, `stale-preview-after-new-merge-is-rejected` |
| Checkpoint retention | `repeat-merge-survives-system-snapshot-expiry` |
| Authorization and rollback | `merge-unauthorized-and-revocation`, `merge-truncated-preview-rejected` |
| Main-target prohibition | `merge-main-target-rejected` |
| Three-branch unprovable base | `three-branch-history-blocks-an-unprovable-base` |

Browser (`logos-branch-workspace.spec.js`, 13/13 passed), including the two
new tests for the revert-preserving reverse merge and the no-op integration
cursor.

## Boundaries respected

- No live migration, deployment, activation or push.
- No destructive cleanup; the isolated test database was truncated only to
  clear leftover rows before re-running the related suites.
- No Review, Approval, Main Merge, UI redesign or version-control rewrite.
- Unrelated staged architecture documents and Aurora changes were not touched.

## Remaining before live merge

Merge into Main, Review and Approval remain out of scope. The three-branch
block is conservative: some provably safe three-branch merges are also
blocked until a later slice establishes a general integration base. Live
feature flags stay OFF.
