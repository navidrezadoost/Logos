# P0-023 Phase 3 — Backend Integration

Status: Phase 3 integration complete. Security gate closed on the CF7-F3 base.
Branch: `logos/p0-023-integration-cf7f3`
Base: `1aaf624d098e22010005a7dbff404d5e51089c3a` (CF7-F3)
Ancestry root: `74f4e307977f132f3b06fa011bd5abe4c92281b9` (branch point from `development`)

This report records what Phase 3 integrated, the base-selection decision, the
migration numbering resolution, and the blockers that stay deferred.

---

## 1. Base-selection decision

The Phase 2 work wrote a standalone CF4 fix on `development` (`c511fbbd02`):
merge and approved-merge take the target Project row `FOR NO KEY UPDATE` before
the under-lock recheck, and the Team cleanup locks every Team Project.

Investigation of CF7-F3 (`1aaf624d09`) showed it already implements the same
protection, more completely:

- `logos_branches.clj` — `lock-merge-project-row!` takes `FOR SHARE OF p` on the
  Project for both Organization and standalone Projects before the recheck.
- `teams.clj` — `lock-team-project-rows-for-cleanup` locks every live Team
  Project `FOR NO KEY UPDATE ORDER BY id` in one statement.
- `files.clj` — `check-file-edit-under-lock!` applies a File->Project lease to
  every file mutation (rename, delete, move).

The GapGPT IR2 witnesses A4 and B6, which reproduce the standalone revocation
race, **pass on CF7-F3**. That is direct proof CF7-F3 closes the window Phase 2
targeted. Phase 2's code is therefore superseded by CF7-F3's equivalent-or-
stronger implementation. The CTO authorized basing the integration on CF7-F3
and keeping the IR2 suite as the security proof.

The result: the integration branch is CF7-F3 plus the R1/R2 design-review and
handoff lineage plus the IR2 witness suite. It does not carry the Phase 2 code,
which is redundant against this base.

## 2. What the branch adds on top of CF7-F3

Commits, oldest first:

`10c6006ceb` R1 — bind design-review feedback to the reviewed revision
(`0166-add-logos-branch-review-comments.sql`, `comments.clj`,
`logos_branch_reviews.clj`, review tests).
`b4a672e228` R2 — developer handoff bound to an approved revision
(`0167-add-logos-branch-handoff.sql`, `logos_branch_reviews.clj`, tests).
`2883104b45` R1 acceptance record.
`c04807a40e` R2 acceptance record.
`77e0270c0b` IR2 witness suite on the CF7-F3 base (rewritten I2/I3, see §4).
`625f216ad6` Phase 1 preservation manifest (see §5).

R1 and R2 cherry-pick cleanly from the R1/R2 lineage: they touch only additive
files plus `migrations.clj` and their own review module. No conflict with
CF7-F3's `logos_branches.clj`, `teams.clj`, or `files.clj` changes.

## 3. Migration numbering — collision resolved

The Phase 1 manifest listed a hard collision on `0166`/`0167` between the R1/R2
lineage and the on-hold Design System/publishing lineage (`40414b719f`).

Resolution: **R1/R2 owns `0166` and `0167`**, the next numbers after CF7-F3,
which ends at `0165`.

- `0166-add-logos-branch-review-comments.sql` — R1
- `0167-add-logos-branch-handoff.sql` — R2

The Design System/publishing lineage stays on hold (`refs/archive/hold/pub-f1`).
When it is brought in it must **renumber to `0168`/`0169`**. That renumbering is
deferred with the lineage, so the blocker is discharged for this phase but
remains open for any later publishing integration.

## 4. The CF4 security gate on this base

The GapGPT IR2 suite (`backend-tests.rpc-logos-cf4-ir2-standalone-test`) runs
on the CF7-F3 base:

| Group | Tests | What it proves |
|---|---|---|
| L-01 | 1 | advisory-lock key blocks a second holder |
| A0–A4 | 5 | direct merge controls, post-check/post-recheck staircase, A4 race closed |
| B0–B6 | 7 | approved Main controls, revocation staircase, B6 race closed |
| I1–I4 | 4 | lock interaction with move-files, rename, delete, cleanup |

A4 and B6 hold the target File row so the merge parks after its lock and
under-lock recheck but before its data read, then run the real
`delete-team-member`. The cleanup must wait for the merge's Project lock and
cannot commit revoked authority inside the window. Both orderings are asserted:
whichever commits first wins, and the merge never persists under revoked
authority.

I2 and I3 are rewritten for this base. On `development` rename and delete did
not take the Project lock, so a held Project lock did not block them. On
CF7-F3 both take the File->Project lease, so a held Project lock **blocks**
them and they complete on release. The tests now assert that lease.

Results on the CF7-F3 base:

- IR2 suite: **17 tests, 120 assertions, 0 failures**, stable across two runs.
- R1/R2 review suite: **29 tests, 194 assertions, 0 failures**.
- Sibling regression (branches, team, file, main-merge): **182 tests, 1352
  assertions, 0 failures**.

## 5. Phase 1 preservation manifest

The manifest (`625f216ad6`) is carried onto this branch so the preservation
evidence sits with the integration. It is a Phase 1 snapshot and is left as
written. Two of its Section 8 blocker items are reconciled here:

- The `0166`/`0167` collision is resolved in §3 (R1/R2 owns them; publishing
  renumbers when un-held).
- The publishing hold remains in force.

The two pre-existing test failures it records
(`rpc_project_test/test-deletion`, `rpc_logos_branch_reviews_http_test/
isolated-runtime-identity`) are confirmed on the frozen base and are not
attributable to this integration.

## 6. Deferred blockers

1. **Publishing / Design System (`40414b719f`, PUB-F1)** stays on hold
   (`refs/archive/hold/pub-f1`). Its lock interaction with the Project-row
   lock, and its `0168`/`0169` renumbering, are deferred to a later phase.

2. **Two pre-existing test failures** remain, as recorded in Phase 1. They are
   environment/preexisting, not caused by this branch.

---

## Integration verdict

CF7-F3 is the correct base: it already closes the CF4 standalone window and
applies the File->Project lease to every file mutation. R1 and R2 land cleanly
on it and own migrations `0166`/`0167`. The GapGPT IR2 witnesses A4 and B6 pass,
proving the security gate stays closed. Phase 2's standalone code is superseded
and not carried. Publishing stays on hold with its renumbering deferred.
