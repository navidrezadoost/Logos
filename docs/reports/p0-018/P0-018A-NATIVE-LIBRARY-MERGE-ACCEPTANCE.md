# P0-018A Native Library-Aware Approved Merge

**Status: PARTIAL — Colors and Typographies Merge; Components and Tokens
Fail Closed**

This report records the P0-018A work: extending the native
Branch -> Review -> Approval -> Protected Main workflow (P0-013C) so that
native library content (colors, typographies) can be merged through the same
fail-closed preview, approval and execution path, while content that cannot be
merged atomically stays fail-closed.

All work ran in an isolated worktree against isolated synthetic accounts and an
isolated PostgreSQL/Valkey runtime. It did not push, deploy, migrate a live
database, activate production features, or touch Deepseek's worktree or the
primary checkout. The fixed test suites were run against fresh isolated
databases.

## 1. Lineage

- Branch: `logos/p0-018a-native-library-approved-merge`
- Worktree: `/home/navidrezadoost/logos-wt/p0-018a`
- Base: `06f63ccc12` (`:books: Record the unified Phase 1 release candidate`)

Commits on the branch above the base:

```
36f1978eb0 :bug: Qualify native library colour merge over real HTTP
156b418991 :bug: Derive HTTP harness identity from the migration registry
e2d00b390d :sparkles: Merge native library colors and typographies through review
```

## 2. Mission

The native Branch merge (P0-012D) and the approved Main merge (P0-013C) already
move page and object content through a read-only three-way preview, a pinned
digest, an explicit approval and an atomic, capability-bound write to Main.
Before P0-018A that preview treated every library map (`:colors`,
`:typographies`, `:components`, `:tokens-lib`) and every other top-level file
key as a single opaque, unsupported change. Any library edit on a branch was
therefore reported unsupported and blocked approval, so native library content
could not reach Main at all.

P0-018A classifies library content by whether a whole asset is an atomic,
self-contained value. Assets that are atomic extend the supported subset;
composite assets keep failing closed.

## 3. What Changed

All changes live in `backend/src/app/rpc/commands/logos_branches.clj`.

- `ignored-file-data-keys` no longer lists `:colors` / `:typographies`; those
  maps are compared per asset instead of as one opaque change.
- `mergeable-library-keys` maps `:colors -> "color"` and
  `:typographies -> "typography"`.
- `opaque-library-keys` (`:components`, `:tokens-lib`, `:tokens-source`,
  `:tokens-status`, `:own-tokens-status`) are reported as unsupported with an
  `:opaque true` marker, so they still fail closed.
- `compare-library-asset` compares one asset id three ways across base, source
  and target, limited to whole-asset add / modify / delete. A source edit and a
  competing target edit of the same asset are a conflict.
- `compare-library` walks each mergeable map and returns change entries scoped
  by asset name and carrying `:asset-id`.
- `compute-preview` includes `compare-library`, and the sort key now includes
  `:asset-id`. Because the digest covers the summary and every change entry,
  the pinned context, stale detection and approval equality all flow through
  the existing review logic with no further change.
- `library-merge-ops` translates winner (`source-only` / `compatible`) library
  entries into the native `:add-color` / `:mod-color` / `:del-color` and
  `:add-typography` / `:mod-typography` / `:del-typography` change ops.
- `merge-ops` computes library ops first, removes library entries before page
  scans, and concatenates library ops with the page/object ops.

`execute-merge!`, `merge-approved-review` and the review/approval commands were
not modified: they already apply `:changes` derived from the preview and
already fail closed on `:conflict` / `:unsupported`.

## 4. Supported and Unsupported Subset (exact boundaries)

| Asset | Change kinds | Merged | Notes |
|-------|--------------|--------|-------|
| Colors | add / modify / delete | Yes | Atomic `{id name color}` map. |
| Typographies | add / modify / delete | Yes | Atomic full typography map. |
| Components | any difference | No | Composite; cross-references page objects. Reported `:opaque`, fails closed. |
| Tokens library | any difference | No | Single composite object. Reported `:opaque`, fails closed. |
| Tokens source/status | any difference | No | Reported unsupported, fails closed. |
| All other top-level keys | any difference | No | Reported unsupported. |

When a preview carries any unsupported (including opaque) or conflicting
entry, approval is rejected with `:review-preview-unsupported` or
`:review-preview-conflict` and Main is untouched. This is why the deliverable
is PARTIAL, not COMPLETE: two of the four library asset families (components,
tokens) are deliberately not mergeable in this slice.

## 5. Verification

Each suite ran against a fresh isolated database on the
`logos-p013d-r1-postgres` container (127.0.0.1:5544) with Valkey at
127.0.0.1:6388, JDK 27.

### New backend regression — `backend-tests.rpc-logos-native-library-merge-test`

11 tests, 74 assertions, 0 failures:

- `added-color-merges-into-main`: an added color reaches Main, prior colors
  survive, revn advances.
- `added-typography-merges-into-main`: an added typography reaches Main.
- `modified-color-merges-into-main`: a seeded color modified on the branch
  replaces the Main value after merge.
- `deleted-color-merges-into-main`: a seeded color deleted on the branch is
  removed from Main.
- `unrelated-library-assets-survive-the-merge`: untouched, deleted and added
  colors are handled independently in one merge.
- `mixed-page-and-color-change-merges-together`: a page rename and a color
  addition merge atomically in one execution.
- `competing-color-edit-is-a-conflict`: two sibling branches editing the same
  color from the shared base produce a `:conflict` entry (the classification
  the approval gate turns into `:review-preview-conflict`).
- `tokens-library-change-fails-closed`: a valid tokens-lib change is reported
  unsupported and blocks approval; Main unchanged.
- `component-change-fails-closed`: a component addition is reported unsupported
  and blocks approval; Main unchanged.
- `suite-detects-a-missing-library-merge`: negative control — stripping
  library-scoped changes from the plan leaves the color out of Main, proving
  the positive assertions depend on the library merge path.
- `failed-library-merge-leaves-main-unchanged`: an injected failure after the
  native persistence point leaves revn, colors, ledger and review status
  unchanged.

### HTTP acceptance — `backend-tests.rpc-logos-main-merge-http-test`

4 tests, 49 assertions, 0 failures, against the real Undertow stack:

- `isolated-runtime-identity`: runtime database and connection user match the
  configured runtime; the migration ledger equals the `app.migrations`
  registry and its newest step.
- `protected-main-denies-direct-write-over-http`: a direct Main write is
  rejected `main-protected`; the branch write succeeds; Main is flagged
  protected.
- `approved-merge-over-http`: the full review/approve/merge cycle, including
  retry replay and post-merge protection.
- `library-color-merges-over-http`: a library color added on a branch over the
  transit `update-file` path lands on Main only after the approved merge.

### Regression (unchanged surfaces)

- `backend-tests.rpc-logos-branches-test`: 55 tests, 359 assertions, 0 failures.
- `backend-tests.rpc-logos-main-merge-test`: 16 tests, 118 assertions,
  0 failures.
- `backend-tests.rpc-logos-branch-reviews-test`: 19 tests, 143 assertions,
  0 failures.

### Formatting

`cljfmt 0.15.5` reports `logos_branches.clj` and both test files formatted
correctly.

## 6. P0-013C Harness Repair (separate commit)

`rpc_logos_main_merge_http_test/isolated-runtime-identity` hardcoded the
migration count (`180`) and latest step and asserted the raw Postgres server
port. The count/step desynced as soon as migrations 0166/0167 were added, and
`current_setting('port')` reports the container's internal port (5432), not the
host-mapped port the URI selects, so the port assertion was wrong for any
docker-published Postgres.

The repair derives the expected count and newest step from the
`app.migrations` registry, and replaces the port literal with the database name
and connection user derived from the configured URI. The check now proves
isolation and ledger-to-registry parity without a literal that desyncs. It is
verified against a fresh isolated database (4 tests, 49 assertions pass).

This is an environment/harness repair, not a change to the product. It is kept
in its own commit, separate from the native merge behavior.

## 7. Invariants Preserved

- One Main write path: `merge-approved-logos-branch-review` ->
  `execute-merge!`. Library content uses it unchanged.
- Fail-closed: unsupported and opaque changes and conflicts block approval;
  invalid merged output is rejected before persistence.
- Atomic: the ledger row, checkpoint and Main revision commit together or not
  at all; a failure leaves Main, ledger and review status unchanged.
- No direct Main write shortcut, no bypass of `:review-preview-unsupported`,
  no library write outside the reviewed plan.

## 8. Decision

**PARTIAL.** Colors and typographies merge through the approved Main workflow
with full preview/approval/atomicity guarantees and are proven at the backend
and the real-HTTP level. Components and the tokens library are intentionally
not merged: they are composite, cross-referencing objects that cannot be applied
as atomic assets, and they stay fail-closed as unsupported. Extending to them is
a separate, larger slice that must model cross-references and referential
integrity inside the merge plan.
