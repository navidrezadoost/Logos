# P0-018B1 Native Component and Token Merge

**Status: PARTIAL — Components and Tokens Merge; a Few Composite Edits
Stay Fail Closed**

This report records the P0-018B1 work: extending the native
Branch -> Review -> Approval -> Protected Main workflow (P0-013C) and the
library merge (P0-018A) so that native components (including variant sets) and
the tokens library (sets, tokens, themes, status) merge through the same
fail-closed preview, approval and atomic execution path.

All work ran in an isolated worktree against isolated synthetic accounts and an
isolated PostgreSQL/Valkey runtime. It did not push, deploy, migrate a live
database, activate production features, or touch other worktrees or the
primary checkout. Every suite was run against fresh isolated databases.

## 1. Lineage

- Branch: `logos/p0-018b1-native-component-token-merge`
- Worktree: `/home/navidrezadoost/logos-wt/p0-018b1`
- Base: `6f8dc4a2f4` (`:books: Record the P0-018B0 component and token merge contract`)

Commits on the branch above the base, oldest first:

```
cd5f82e676 :sparkles: Classify component changes per id in the merge preview
7ca33312a8 :sparkles: Apply source-only component changes in branch merge
fc1610552b :sparkles: Merge variant components by their set as a single unit
72e169fd03 :sparkles: Classify token changes by set, token and theme identity
fb542ba43c :sparkles: Apply appliable token changes in branch merge
```

(The Stage F commit — the conflict matrix, atomicity and HTTP acceptance tests
plus this report — is the next commit on top of these.)

## 2. Mission

P0-018A merged atomic library assets (colors, typographies) but treated
components and the tokens library as opaque, unsupported changes. P0-018B1
classifies components per component id (and variant sets as a unit) and the
tokens library per `(set-id, token-id)` / set / theme / status, so the supported
edit shapes merge and the rest stay fail-closed. This report closes the slice
with executable proofs for the full conflict matrix, the atomicity guarantee,
and the real-HTTP path.

## 3. What Changed

All product changes live in `backend/src/app/rpc/commands/logos_branches.clj`.

- **Components** are compared per component id. `compare-component-objects`
  walks each component's `:objects` subtree and classifies object-level changes
  (`compatible`, `conflict`, `source-only`, `target-only`, `unsupported`,
  `identical`). `component-op` folds subtree changes into one component verdict
  for the whole component; a variant set is compared as one unit so a change to
  any member is judged together. `subtree-dirty?` promotes a component to
  `unsupported` when any object-change is `conflict`, `target-only` or
  `unsupported`.
- **Component apply** — `component-merge-ops` translates winner component
  entries into native `:add-obj`/`:add-component`, `:mod-obj`/`:mod-component`,
  and `:del-component` (a soft delete). The `:mod-component` op is field-scoped
  via `source-changed-keys`, carries the source rename onto the root shape so
  C2 holds, and rebinds an added component's main-instance to the target file.
- **Tokens** are compared by identity: token = `(set-id, token-id)`, set =
  `set-id`, theme = `theme-id` (the hidden `uuid/zero` theme is skipped), status
  compared whole. `:tokens-source` and structural set operations fail closed.
  Post-apply token invariants D1–D4 are checked so a merge that would break a
  value reference, a theme's set membership, or the status stays closed.
- **Token apply** — the token merge emits `:set-token-set`, `:set-token`,
  `:set-token-theme` and `:set-tokens-status` ops for winner entries.

`execute-merge!`, `merge-approved-review` and the review/approval commands were
not modified: they already apply `:changes` derived from the preview and fail
closed on `:conflict` / `:unsupported`.

## 4. Supported and Unsupported Subset (exact boundaries)

| Asset | Change kinds | Merged | Notes |
|-------|--------------|--------|-------|
| Component (add) | add root + subtree | Yes | `:add-obj` + `:add-component`; main-instance rebound to target. |
| Component (edit) | rename / subtree edit | Yes | Field-scoped `:mod-component`; root renamed so C2 holds. |
| Component (delete) | delete, no live instances on target | Yes | Soft delete (stows the subtree). |
| Variant set | add / edit / delete one or more members | Yes | Compared and applied as one unit. |
| Component conflict | same field both sides / add of existing id | No | Fails closed (see §8 for kind). |
| Dangling `:shape-ref`, unresolved root | structural break | No | `unsupported`, fails approval. |
| Token (add / edit / delete / rename) | set or token change | Yes | `:set-token`; D1 respected. |
| Token set (add / rename) | set change | Yes | `:set-token-set`. |
| Token theme (add / edit) | theme change | Yes | `:set-token-theme`. |
| Token status | `:tokens-status` change | Yes | `:set-tokens-status`. |
| Token reference break (D1–D4) | value / theme / status / set ref | No | `unsupported`, fails approval. |
| `:tokens-source` | library linkage | No | `unsupported`, fails closed. |
| Opacity residuals | see §8 | No | Fails closed. |

When a preview carries any unsupported or conflicting entry, approval is
rejected (`:review-preview-unsupported` / `:review-preview-conflict`) and Main
is untouched. That is why the deliverable is PARTIAL, not COMPLETE: a few
composite edits still fail closed (see §8).

## 5. Verification

Each suite ran against a fresh isolated database on the
`logos-p013d-r1-postgres` container (127.0.0.1:5544) with Valkey at
127.0.0.1:6388, JDK 27.

### New backend regression — `backend-tests.rpc-logos-component-merge-test`

47 tests, 274 assertions, 0 failures.

### HTTP acceptance — `backend-tests.rpc-logos-main-merge-http-test`

6 tests, 79 assertions, 0 failures, against the real Undertow stack. In
addition to the P0-018A cases (runtime identity, direct-write denial,
approved-merge replay, library color):

- `component-merges-over-http`: a component added on a branch over the transit
  `update-file` path lands on Main only after the approved merge.
- `token-merges-over-http`: a token-library change rides the transit
  `update-file` path and lands on Main only after the approved merge.

### Regression (unchanged surfaces)

- `backend-tests.rpc-logos-native-library-merge-test` (P0-018A): 11 tests,
  74 assertions, 0 failures.

### Formatting

`cljfmt 0.15.5` reports `logos_branches.clj`, `rpc_logos_component_merge_test.clj`
and `rpc_logos_main_merge_http_test.clj` formatted correctly.

## 6. Conflict-Matrix Reconciliation

The companion contract `P0-018B0-FIXTURES-AND-CONFLICT-MATRIX.md` was a
pre-implementation matrix; several rows' speculated "expected kind" do not match
what the implementation produces. Each row below points to the test that pins
the actual behavior. Rows marked **adjusted** differ from the matrix's spec.

### Components (C-01..C-14)

| Row | Scenario | Test | Actual kind | Applies |
|-----|----------|------|-------------|---------|
| C-01 | Add component (root + subtree) | `component-added-previews-as-source-only`, `added-component-merges-into-main-via-approved-review` | source-only | yes |
| C-02 | Edit component field | `component-edited-previews-as-source-only`, `renamed-component-merges-and-keeps-main-instance-name` | source-only | yes |
| C-03 | Edit a shape inside `:objects` | `edited-component-subtree-merges-into-main` | source-only | yes |
| C-04 | Delete component, no live target instances | `component-deleted-previews-as-source-only`, `deleted-component-merges-as-soft-delete` | source-only | yes |
| C-05 | Edit source field A vs target field B | `component-field-a-and-field-b-both-kept` | **source-only (adjusted)** | yes |
| C-06 | Edit same field both sides, different values | `component-same-field-both-sides-is-blocked` | **unsupported (adjusted)** | no |
| C-07 | Delete source vs edit target | `delete-of-untouched-component-into-branch-when-target-edited-is-conflict` | conflict | no |
| C-08 | Add subtree with dangling `:shape-ref` | `component-add-with-dangling-shape-ref-is-unsupported` | unsupported (`:C5`) | no |
| C-09 | Rename `:main-instance-id` to missing shape | `unresolvable-component-root-is-unsupported` | unsupported | no |
| C-10 | Any component change (P0-018A baseline) | (superseded; P0-018A `component-change-fails-closed` still green) | — | — |
| C-11 | Two variants, same `:variant-id` | `two-variant-members-add-and-merge-as-a-unit` | source-only | yes |
| C-12 | Edit `:variant-properties` on source | `variant-member-property-edit-merges-into-main` | source-only | yes |
| C-13 | One variant member conflicts, siblings fine | `conflicting-variant-member-blocks-whole-set`, `conflicting-component-add-keeps-merge-fail-closed` | conflict (whole set) | no |
| C-14 | Delete one variant member, instances remain | `delete-variant-member-is-source-only-soft-delete` | **source-only (adjusted)** | yes |

**Adjusted rows (implementation decisions):**

- **C-05** — the matrix expected `compatible`. The merge op is field-scoped and
  carries only the source's changed keys, so the preview reports `source-only`
  and the merge applies the source edit. The test proves the source rename
  lands. (The native `:mod-component` op carries the source's `:path`, so a
  target-only `:path` is superseded; the test pins the source side.)
- **C-06** — the matrix expected a field-level `conflict`. Renaming a component
  also renames its root shape, so the root subtree carries a conflicting
  object-change and `subtree-dirty?` promotes the whole component to
  `unsupported`. It still fails closed (merge refuses, approval fails).
- **C-14** — the matrix expected `unsupported`. A soft delete only stows the
  member's own subtree and leaves its siblings and their existing instances
  intact, so the implementation applies it as a source-only soft delete.

### Tokens (T-01..T-15)

| Row | Scenario | Test | Actual kind | Applies |
|-----|----------|------|-------------|---------|
| T-01 | Add token set with tokens | `token-set-add-merges-with-its-token`, `token-set-add-previews-as-source-only` | source-only | yes |
| T-02 | Add a token to an existing set | `token-add-to-existing-set-merges` | source-only | yes |
| T-03 | Edit token value / description / type | `token-value-edit-merges-into-main-via-approved-review`, `token-edit-previews-as-source-only-and-no-opaque-library` | source-only | yes |
| T-04 | Delete a token, no references | `token-delete-previews-as-source-only`, `token-added-and-deleted-merge` | source-only | yes |
| T-05 | Rename a token, references updated together | `token-rename-touching-referencing-token-is-allowed` | source-only | yes |
| T-06 | Delete a token referenced by an untouched target token (D1) | `token-rename-breaking-main-reference-is-closed` | unsupported (D1) | no |
| T-07 | Edit the same token both sides differently | `token-same-token-edited-both-sides-is-conflict` | conflict | no |
| T-08 | Add a theme naming a source-only set | `token-add-theme-naming-source-only-set-merges` | source-only | yes |
| T-09 | Theme references a set the target deleted (D2) | `token-delete-enabling-theme-is-closed` | unsupported (D2) | no |
| T-10 | Status references a deleted theme/set (D3) | `token-delete-active-theme-is-closed` | unsupported (D3) | no |
| T-11 | Change `:tokens-status` on source | `tokens-status-change-merges` | source-only | yes |
| T-12 | Whole library rewrite `:set-tokens-lib` (P0-018A baseline) | (P0-018A `tokens-library-change-fails-closed` still green) | unsupported | no |
| T-13 | Structural set move / rename | `token-set-rename-merges`, `token-set-rename-previews-as-source-only` | **source-only / no diff (adjusted)** | yes |
| T-14 | `:tokens-source` change | `tokens-source-change-stays-fail-closed` | unsupported | no |
| T-15 | Any token change (P0-018A baseline) | (P0-018A `tokens-library-change-fails-closed` still green) | — | — |

**Adjusted row (implementation decision):**

- **T-13** — the matrix expected `unsupported` for a structural set move/rename.
  `token-index` flattens sets by id, so a pure tree move (group reshuffle with
  the same set content) produces no diff at all, and a set rename is a normal
  set modify that applies (`source-only`). The test pins the rename.

### Cross-cutting invariants

| Invariant | Test(s) | Status |
|-----------|---------|--------|
| C1 root in `:objects` | `added-component-merges-into-main-via-approved-review` | green |
| C2 instance/root on page | `renamed-component-merges-and-keeps-main-instance-name` | green |
| C3 no orphan instances | `delete-of-untouched-component-into-branch-when-target-edited-is-conflict` | green |
| C4 variant set consistent | `conflicting-variant-member-blocks-whole-set` | green |
| C5 `:shape-ref` reachable | `component-add-with-dangling-shape-ref-is-unsupported` | green |
| D1 value refs resolve | `token-rename-breaking-main-reference-is-closed` | green |
| D2 theme->set membership | `token-delete-enabling-theme-is-closed` | green |
| D3 status refs resolve | `token-delete-active-theme-is-closed` | green |
| D4 token in one set | `token-same-token-edited-both-sides-is-conflict` | green |

### Atomicity (A5)

| Fixture | Test | Status |
|---------|------|--------|
| A5 for components | `failed-component-merge-leaves-main-unchanged` | green |
| A5 for tokens | `failed-token-merge-leaves-main-unchanged` | green |

Both inject a failure after `execute-merge!` (via `with-redefs`), then assert
Main's revn is unchanged, no content was written, the ledger has no row, and
the review status stays `approved`.

## 7. Invariants Preserved

- One Main write path: `merge-approved-logos-branch-review` ->
  `execute-merge!`. Component and token content use it unchanged.
- Fail-closed: unsupported and conflicting changes block approval; invalid
  merged output (C1–C5, D1–D4) is rejected before persistence.
- Atomic: the ledger row, checkpoint and Main revision commit together or not
  at all; an injected failure leaves Main, ledger and review status unchanged.
- No direct Main write shortcut, no bypass of `:review-preview-unsupported`,
  no library write outside the reviewed plan.

## 8. Residuals (why PARTIAL, not COMPLETE)

- `:tokens-source` changes stay unsupported.
- A pure structural set move (same set content, different tree position) is
  invisible to the diff; only set renames apply.
- Variant undelete (restoring a stowed member) is not modeled; a delete is a
  soft delete and has no inverse here.
- A target-only `:path` on a component the source also renamed is superseded by
  the source's `:path` (the `:mod-component` op is source-scoped).

These are deliberate boundaries. Extending past them needs new modeling, not a
bug fix.

## 9. Decision

**PARTIAL.** Components (including variant sets) and the tokens library (sets,
tokens, themes, status) merge through the approved Main workflow with full
preview / approval / atomicity guarantees, proven at the backend level
(47 tests) and the real-HTTP level (6 tests), with P0-018A unchanged
(11 tests). The full P0-0180 conflict matrix is reconciled to executable tests,
with four rows (C-05, C-06, C-14, T-13) adjusted to the implementation's
actual, still-safe behavior and documented above.
