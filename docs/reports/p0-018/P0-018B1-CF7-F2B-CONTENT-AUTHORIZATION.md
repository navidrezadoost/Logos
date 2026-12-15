# P0-018B1-CF7-F2B -- File Content Authorization Under Lock

Status: IMPLEMENTED -- INDEPENDENT SECURITY REVIEW PENDING -- NO PUSH
Branch: `logos/p0-018b1-cf7-f2-file-write-authorization`
Source commit (covers slice A and slice B): `2c13c74ed4`
Base (F1 implementation): `1ac1a3f91b`
Vulnerable baseline (CF7): `8d9b7ee9bf`
GapGPT six-RPC harness: `c347ef038eb96885868a83641b2a9d40399099f3`
(`/tmp/logos-cf7-f1-ir0`, not modified)

## 1. Mission

Slice A closed the post-authorization window for the File lifecycle RPCs
(`rename-file`, `delete-file`, `create-file`). Slice B does the same for the
two File content RPCs:

- `update-file`
- `create-logos-branch`

Both took the File advisory lock (`db/xact-lock!`) after an authorization
check and wrote content with nothing tying the decision to the write. A Team
role demotion or a Project grant revocation that commits while the RPC waits
on the advisory lock leaves the content write authorized by authority that no
longer exists.

## 2. Reproduction On The Vulnerable Baseline

The GapGPT harness at `c347ef038e` runs the same demotion-during-wait race
for all six RPCs against `8d9b7ee9bf`. `update-file` and `create-logos-branch`
are among the six that commit after the revocation (6 tests, 46 assertions, 0
failures on the baseline).

## 3. The Fix (already in `2c13c74ed4`)

Both RPCs now take the File advisory lock first, then the shared Project row
lock, then re-check authority under it:

- `update-file`: initial `check-edition-permissions!` (fast fail) ->
  `db/xact-lock!` -> `files/check-file-edit-under-lock!` (Project
  `FOR SHARE` + re-check) -> the existing content write.
- `create-logos-branch`: initial `check-edition-permissions!` ->
  `ensure-main-branch!` -> `db/xact-lock!` on the source File ->
  `files/check-file-edit-under-lock!` on the branch file -> snapshot,
  working file, insert.

The order File advisory -> Project row matches `merge-logos-branch`, so the
two never form a wait cycle.

## 4. Tests

`backend/test/backend_tests/rpc_logos_cf7f2_content_authorization_test.clj`

Result on the fix: **4 tests, 14 assertions, 0 failures.**

- `update-file`: allowed (revision advances); denied when the demotion commits
  while the RPC waits on the held advisory lock (fail closed, revision
  unchanged).
- `create-logos-branch`: allowed (named branch row present); denied in the
  same wait window (fail closed, no branch row inserted).

Each race test parks the RPC on the same advisory lock by holding
`db/xact-lock!` from a separate connection, commits the demotion while the
RPC waits, then releases. The demotion takes Project `FOR NO KEY UPDATE` and
never needs the advisory lock, so it commits during the wait.

A note on the test harness: the holder connection disables
`idle_in_transaction_session_timeout` for itself, because the test database
sets a short timeout and the holder would otherwise be killed while parked.

## 5. Lock Compatibility And Order

Same analysis as slice A. The Team writers take Project `FOR NO KEY UPDATE`
on every live Project of the Team; that conflicts with the `FOR SHARE` both
RPCs take, so a demotion commits before the lock is granted or waits for the
transaction, and either way the re-check sees it. The File advisory -> Project
order is the same one `merge-logos-branch` uses.

## 6. Regression Status

Both RPCs run in the existing branch and file suites, which were green on the
fix (see the slice A report): `rpc-logos-branches-test` and
`rpc-logos-main-protection-test` (70 tests, 406 assertions, 0 failures),
`rpc-file-update-repair-test` (14 / 96 / 0), and `rpc-file-security-test`
(8 / 54 / 0). The single regression failure named there,
`rpc-project-test/test-deletion`, is pre-existing and reproduces on the
untouched base.

## 7. Scope And Hold

- No schema or migration change.
- No change to `2c13c74ed4`, `1ac1a3f91b`, or the GapGPT harness.
- Slice A and slice B share the source commit; this report and the slice B
  tests land in a separate commit on top, not by amending it.
- Nothing pushed; no Main merge.

Acceptance by an independent security reviewer is still required.
