# P0-018B1-CF7-F2A -- File Lifecycle Authorization Under Lock

Status: IMPLEMENTED -- INDEPENDENT SECURITY REVIEW PENDING -- NO PUSH
Branch: `logos/p0-018b1-cf7-f2-file-write-authorization`
Base (F1 implementation): `1ac1a3f91b`
Pathological reference (F1 docs HEAD): `6dcb289f8f`
Vulnerable baseline (CF7): `8d9b7ee9bf`
GapGPT six-RPC harness: `c347ef038eb96885868a83641b2a9d40399099f3`
(`/tmp/logos-cf7-f1-ir0`, not modified)

## 1. Mission

CF7 serialized the Team role writers and grant writers against the Merge and
Publish recheck, and F1 extended that to `move-files`. A readiness review
found five more File mutation RPCs that decide edit authority and then write
with nothing tying the decision to the write:

- `rename-file`, `delete-file` (lifecycle)
- `create-file` (lifecycle)
- `update-file`, `create-logos-branch` (content)

A Team role demotion or a Project grant revocation that commits between the
decision and the write leaves the write authorized by authority that no
longer exists. CF7-F2 closes that window with a shared Project row lock taken
before the write, plus a permission re-check while the lock is held.

Slice A (this report) covers the lifecycle RPCs. Slice B covers the content
RPCs.

## 2. Independent Reproduction (before the fix)

The GapGPT harness at `c347ef038e` runs the same demotion-during-wait race
for all six RPCs against the vulnerable baseline `8d9b7ee9bf`. Result on the
baseline: **6 tests, 46 assertions, 0 failures** -- every race writes after
the revocation. The bypass is real for all six.

## 3. Root Cause

Each RPC reads the File or Project, calls `check-edition-permissions!`, and
then writes, with no lock held across the two steps. Effective authority for
a standalone Project is `team_profile_rel.can_edit` UNION
`project_profile_rel.can_edit` (`sql:project-permissions`). A demotion sets
`can_edit = false`, so a re-check after the demotion would deny -- but no
re-check happened. The decision and the write have no common lock.

## 4. The Fix

Two helpers:

- `files/check-file-edit-under-lock!` takes `FOR SHARE` on the Project row the
  File lives in, then re-runs `check-edition-permissions!` while the lock is
  held. `rename-file` and `delete-file` call it in place of the bare check.
- `projects/check-edition-permissions-under-lock!` takes `FOR SHARE` on the
  Project row, then re-checks. `create-file` calls it after its existing Team
  `FOR UPDATE`.

The lock is taken before the check and the check runs after the lock is
granted. A revocation that committed before the lock is seen; one that tries
to commit after waits for this transaction.

## 5. Lock Compatibility

Probed against the live PostgreSQL before coding:

- Team writers (`update-team-member-role`, `leave-team`,
  `delete-team-member`) take `FOR NO KEY UPDATE` on every live Project
  (`teams.clj sql:lock-team-project-rows-for-cleanup`). That conflicts with
  the `FOR SHARE` this fix takes.
- Organization Project grant writers take `FOR UPDATE OF p`, which also
  conflicts with `FOR SHARE`.
- Merge and Publish hold the same Project rows `FOR SHARE`; `FOR SHARE` does
  not conflict with `FOR SHARE`, so a File edit never forms a wait cycle with
  them.

## 6. Lock Order (deadlock safety)

The only ordering constraint is `create-file`, which already takes Team
`FOR UPDATE` before the Project lock, so its order is Team -> Project. The
Team writers take Team `FOR NO KEY UPDATE` and then write every Project row.
Taking Project `FOR SHARE` before Team `FOR UPDATE` forms a cycle; a live
probe reproduced `40P01 deadlock detected` for that inverted order. The fix
keeps Team -> Project for `create-file` and never takes the two in reverse.

`rename-file`, `delete-file`, `update-file`, and `create-logos-branch` take no
Team lock, so their Project `FOR SHARE` never inverts anything.

## 7. Tests

`backend/test/backend_tests/rpc_logos_cf7f2_file_lifecycle_authorization_test.clj`

Result on the fix: **9 tests, 27 assertions, 0 failures.**

- Rename: allowed; denied when the demotion commits while the RPC waits on a
  held `file` table lock; denied after revocation.
- Delete: allowed; denied in the same wait window; denied after revocation.
- Create: allowed; denied in the same wait window (RPC parked at its Team
  `FOR UPDATE`, demotion of every Project commits, RPC then fails closed at
  the Project lock with no File row written); denied after revocation.

The race tests assert three things on the fix: the demotion commits, the
re-check sees `can_edit = false`, the RPC fails closed, and nothing is
persisted. The GapGPT harness on the baseline shows the opposite outcome.

## 8. Regression Run

Clean database (`penpot_cf7f2a_qa1`, PostgreSQL 15.20 on port 5544, Valkey on
6388, JDK 27, `-Sthreads 1`):

| Suite | Result |
|-------|--------|
| CF7-F2 slice A | 9 / 27 / 0 |
| rpc-file-test, rpc-project-test, rpc-team-test | 121 / 931 / 1 |
| rpc-logos-branches-test, rpc-logos-main-protection-test | 70 / 406 / 0 |
| rpc-file-update-repair-test | 14 / 96 / 0 |
| rpc-file-security-test | 8 / 54 / 0 |

The single failure is `rpc-project-test/test-deletion`, which fails the same
way on the untouched base `1ac1a3f91b` (verified by stashing the change and
running it alone: 1 test, 13 assertions, 1 failure, identical error). It
exercises `get-project-files` after project soft-deletion and does not touch
the rename, delete, or create-file paths. It is pre-existing and not caused
by this change.

## 9. Scope And Hold

- No schema or migration change.
- No change to `1ac1a3f91b` or to the GapGPT harness.
- No cross-workstream merge; no Main merge; nothing pushed.
- Slice B (`update-file`, `create-logos-branch` race tests and report) is
  separate and lands on top of this commit, not by amending it.

Acceptance by an independent security reviewer is still required.
