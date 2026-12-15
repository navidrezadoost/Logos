# P0-018B1-CF7-F1 -- Move Files Post-Authorization TOCTOU Recovery

Status: IMPLEMENTED -- INDEPENDENT ACCEPTANCE PENDING -- INTEGRATION HOLD --
LIVE NO-GO
Branch: `logos/p0-018b1-cf7-f1-file-mutation-authorization`
Base (CF7 HEAD): `8d9b7ee9bf`
CF7 production commit: `c88ee694d0` (ancestor of the base)
CF7 readiness finding (IR0): `f92ae0d9e8` (report + reproducer only; no
production source)
Publishing reference: `40414b719f` (not modified, not merged)

## 1. Mission

CF7 (`8d9b7ee9bf`) serialized the Team role writers and the grant writers
against the Merge and Publish recheck. An independent readiness review (IR0,
`f92ae0d9e8`) rejected CF7 because `move-files` still made a scope change
under authority it had checked before a concurrent demotion or grant
revocation committed -- a post-authorization TOCTOU. F1 had to:

1. Reproduce the defect independently on the real CF7 HEAD.
2. Root-cause the mutated path.
3. Correct the protected mutation path without weakening authorization and
   without breaking Merge, Review, or Publishing lock compatibility.
4. Audit adjacent File RPCs.
5. Leave acceptance to an independent reviewer.

## 2. Independent Reproduction (before the fix)

The IR0 reproducer (`backend/test/backend_tests/rpc_logos_cf7_move_files_authorization_test.clj`
at `f92ae0d9e8`) was copied unchanged onto CF7 HEAD `8d9b7ee9bf` and run
against a disposable database (`penpot_cf7f1_qa1`, PostgreSQL 15.20, JDK 27).

Result: **1 test, 9 assertions, 0 failures.** The reproducer asserted that
the File **moves** after the editor is demoted to `:viewer` while the move
waits on the File row. It passed. **The bypass is real on CF7 HEAD.**

## 3. Root Cause

Order in `move-files` (`backend/src/app/rpc/commands/management.clj`) at
`8d9b7ee9bf`:

1. `sql:get-files` -- unlocked read of the File rows.
2. `check-edition-permissions!` on destination and every source Project --
   the authorization decision.
3. Team-compatibility and file-feature checks.
4. `sql:move-files` -- `UPDATE file SET project_id`, the scope change. This
   waits on the File row and holds no Project authorization lock.
5. Project `modified-at` updates (too late to matter).

The authorization decision (step 2) and the scope change (step 4) have no
common lock. A `update-team-member-role` demotion or a grant revocation that
commits while step 4 waits on the File row leaves step 4 authorized by
authority that no longer exists.

Effective authority for a standalone Project is `team_profile_rel.can_edit`
UNION `project_profile_rel.can_edit` (`sql:project-permissions`). A
demotion sets `can_edit = false`, so a permission re-check after the demotion
would deny -- but no re-check happened.

### 3.1 Lock-mode contradiction (resolved with live evidence)

The IR0 report stated `FOR NO KEY UPDATE` **conflicts** with `FOR SHARE`.
Two CF7 comments in `teams.clj` claimed the opposite ("does not conflict ...
never wait on each other"). A live probe on PostgreSQL 15.20 settled it:

| Holder mode       | Contender mode     | Wait     |
|-------------------|--------------------|----------|
| `FOR SHARE`       | `FOR NO KEY UPDATE`| ~2016 ms (conflict) |
| `FOR NO KEY UPDATE`| `FOR SHARE`       | ~2013 ms (conflict, reverse) |
| `FOR SHARE`       | `FOR SHARE`        | ~11 ms (compatible) |

IR0 was correct. The CF7 lock **mechanism** works (the demotion does wait on
a `FOR SHARE`). Only the comment rationale was false. Both comments are
corrected in this change.

## 4. Effective Permissions

- Standalone Project: Team edit OR explicit Project grant (`can_edit`).
- Organization Project: Organization grant path
  (`project_profile_rel`), read through `get-organization-project-permissions`.
- Demotion (`update-team-member-role`) changes `team_profile_rel`; grant
  revocation changes `project_profile_rel`. Both reduce effective authority.

## 5. Correction -- Before / After

### 5.1 Lock order and SQL (after the fix)

`move-files` now runs:

1. Initial unlocked read (`files0`) only to learn which Projects to lock.
2. Reject empty source and same-project early.
3. `lock-projects-for-file-move!` -- `SELECT id FROM project WHERE id = ANY(?) AND deleted_at IS NULL ORDER BY id ASC FOR SHARE`
   on every source Project and the destination, in one statement and in
   deterministic id order.
4. Re-read the File rows under the lock. If the source set changed, raise
   `:conflict :file-move-source-changed` (fail closed).
5. Reject any Project that no longer exists (deleted while waiting).
6. `check-edition-permissions!` on destination, then sources -- **now under
   the lock**.
7. Team-compatibility and file-feature checks.
8. `sql:move-files` (`UPDATE file SET project_id`), still holding the
   Project locks until commit.
9. Broken-relation cleanup, modified-at updates.

Lock order `Project FOR SHARE -> UPDATE file` cannot cycle with:

- Merge (`file advisory -> Project FOR SHARE -> persist`): advisory locks and
  row locks do not conflict; `FOR SHARE` vs `FOR SHARE` is compatible.
- Publishing (`Project FOR SHARE -> ...`): `FOR SHARE` vs `FOR SHARE` is
  compatible.
- Cleanup / role writers (`FOR NO KEY UPDATE`, `ORDER BY id`): they conflict
  with `FOR SHARE`, so they wait for the move -- that is the fix.
- Grant writers (`FOR UPDATE OF p`): conflict with `FOR SHARE`, so they wait.

### 5.2 Why `FOR SHARE`, not `FOR UPDATE`

A blocking `FOR UPDATE OF p` here would conflict with Merge and Publishing,
which hold the same rows `FOR SHARE`, and form a wait cycle (`40P01`).
`FOR SHARE` is compatible with those readers and still conflicts with the
writer modes that reduce authority.

## 6. Corrected Persistence

The scope change is `UPDATE file SET project_id`. It now runs only after the
Project locks are held and the permission re-check passed under them. A
revocation that commits first is observed by the re-check (the move fails
closed). A revocation that arrives during the move waits for the Project
lock and commits after the move.

## 7. Adjacent File RPC Inventory

| RPC | Mutation | Classification | Evidence |
|-----|----------|----------------|----------|
| `move-files` | `UPDATE file.project_id` | **UNPROTECTED (fixed here)** | no Project lock before the scope change |
| `move-project` | `UPDATE project.team_id` via `db/update!` | PROTECTED | row lock on `project` is the serialization point; also rejects Organization Projects |
| `duplicate-file/project/team` | create new objects | NOT RELEVANT | do not reduce authority on existing objects |
| `clone-template` | create into project | NOT RELEVANT | creates, does not move authorization |
| `delete-file` | soft-delete | PROTECTED | authority resolved on the same row it mutates |
| `update-team-member-role` / `leave-team` / `delete-team-member` | `team_profile_rel` / cleanup | PROTECTED (CF7) | `FOR NO KEY UPDATE` on all Team Projects, `ORDER BY id` |
| grant writers (`projects.clj`) | `project_profile_rel` | PROTECTED | `FOR UPDATE OF p` on the Project |
| Merge (`logos_branches.clj`) | `UPDATE file` + `UPDATE project` | PROTECTED | file advisory -> Project `FOR SHARE` -> persist |
| Publishing | read-only authority, write on publish | PROTECTED | Project `FOR SHARE` -> Org -> grants -> review |

No other File RPC presents the `move-files` pattern (unlocked authorization
decision followed by a scope change with no Project lock).

## 8. Adversarial Results

New suite: `backend/test/backend_tests/rpc_logos_cf7_move_files_authorization_test.clj`.
Disposable database `penpot_cf7f1_qa2`, PostgreSQL 15.20, JDK 27.

| Test | Case | Post-fix |
|------|------|----------|
| F1-01 | committed Team demotion -> move fails closed | PASS |
| F1-02 | committed Organization grant revocation -> move fails closed | PASS |
| F1-03 | **DECISIVE:** `FOR NO KEY UPDATE NOWAIT` on the Project while the move is parked fails because the move holds `FOR SHARE` | PASS |
| F1-04 | no contention -> move succeeds | PASS |
| F1-05 | concurrent relocation of a selected File -> move fails closed | PASS |
| F1-06 | move compatible with a concurrent `FOR SHARE` reader (no cycle) | PASS |

Post-fix: **6 tests, 25 assertions, 0 failures.**

Discriminator proof: with the production fix stashed (CF7 HEAD `8d9b7ee9bf`
behaviour) the same suite gives **1 failure -- F1-03** (the `NOWAIT` writer
lock succeeded, because the pre-fix move held no Project lock). All other
tests pass on both, confirming F1-03 is the precise TOCTOU probe.

## 9. Regression Results

Run on fresh disposable databases against the fix.

| Suite | Result |
|-------|--------|
| `rpc-team-test` | 61 tests, 385 assertions, 0 failures |
| `rpc-project-test` | 10 tests, 56 assertions, **1 failure (pre-existing)** |
| `rpc-logos-organizations-test` | 15 tests, 93 assertions, 0 failures |
| `rpc-logos-branches-test` | 55 tests, 359 assertions, 0 failures |
| `rpc-logos-cf7-team-writer-serialization-test` | 11 tests, 76 assertions, 0 failures |
| `rpc-logos-cf4-team-revocation-test` | 8 tests, 50 assertions, 0 failures |
| `rpc-logos-cf6-unified-authorization-test` | 12 tests, 72 assertions, 0 failures |

The single `rpc-project-test/test-deletion` failure (an `object-not-found` on
`get-project-files` after the objects-gc task) reproduces **identically** on
baseline CF7 HEAD `8d9b7ee9bf` without this change. It is pre-existing and
unrelated to `move-files`. It was also noted by IR0.

## 10. Remaining Risks

- `FOR SHARE` on every source and the destination serializes the move with
  team-cleanup and grant writers. Two concurrent moves with overlapping
  Project sets are ordered by `ORDER BY id`, so they cannot cycle, but they do
  serialize.
- Multi-file moves read the File rows twice. A concurrent relocation between
  the two reads fails the move closed (`:file-move-source-changed`); the
  caller must retry. This is intentional.
- The fix is not exercised by Merge, Review, or Publishing end-to-end in this
  change; only lock compatibility with their `FOR SHARE` readers is proven
  (F1-06) plus the live lock-mode probe.

## 11. Independent-Acceptance Requirements

This change is not self-accepted. An independent reviewer must:

1. Re-run the CF7-F1 suite on a disposable database and confirm F1-03 fails on
   CF7 HEAD `8d9b7ee9bf` and passes after the fix.
2. Confirm the `teams.clj` comment corrections match the live PG 15.20
   lock-mode table in section 3.1.
3. Confirm `rpc-project-test/test-deletion` fails identically on the baseline
   (pre-existing).
4. Review the lock order in section 5 against Merge and Publishing.
5. Decide acceptance. This document does not.

Integration remains on hold; Live remains NO-GO.
