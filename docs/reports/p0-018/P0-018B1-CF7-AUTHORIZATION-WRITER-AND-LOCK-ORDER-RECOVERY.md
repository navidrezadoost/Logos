# P0-018B1-CF7 — Authorization Writer and Lock-Order Recovery

Status: IMPLEMENTED — INDEPENDENT ACCEPTANCE PENDING
Branch: `logos/p0-018b1-cf7-team-writer-serialization-recovery`
Base (CF6 candidate): `911f1f3af0`
CF6 production commit: `2f48ac8a60` (ancestor of the base)
Independent CF6 rejection: `03bb20a53c` (tests + report only; no production
source)
Publishing reference: `40414b719f` (not modified, not merged)

## 1. Mission

Independent review rejected CF6 (`03bb20a53c`) because two defect classes
survived it. CF7 must close both without weakening authorization and without
breaking Merge, Review, or Publishing:

1. **Role-demotion TOCTOU.** `update-team-member-role` reduces a member's
   effective authority but wrote only `team_profile_rel`; it took no Project
   lock. A direct merge or an approved Main merge that had already rechecked
   its authority, then blocked on a working-file row, resumed after the
   demotion and committed under the stale authority.
2. **Owner leave-team lock inversion.** `leave-team` owner transfer wrote
   `team_profile_rel` first and locked the Project rows after. Publishing
   locks the Project row `FOR SHARE` first and reads `team_profile_rel` after.
   The two form a wait cycle, PostgreSQL `40P01`.

## 2. Reproduction (before the fix)

All runs: PostgreSQL 15.20, isolated database `penpot_cf7qa1`, JDK 27.

| Defect | Harness | Result on base `911f1f3af0` |
| --- | --- | --- |
| Role-demotion TOCTOU | IR1 tests `ir1-role-demotion-…`, `ir1-approved-role-demotion-…` | 14 tests / 95 assertions / 0 failures — the tests *pass* while asserting the unauthorized commit (status `ok`, revision incremented, ledger row written after the demotion) |
| Role-demotion TOCTOU | CF7-11 / CF7-12 (new) | fail: the demotion does not block (`demote-early=true`), and edit authority is already gone while the merge is parked |
| Owner lock inversion | CF6 probe `owner-leave-team-vs-publishing-lock-order-can-deadlock` | deadlock confirmed (probe asserts `40P01`) |
| Owner lock inversion | CF7-15 (new) | fail: Publishing stand-in gets `40P01` instead of `:granted` |

The CF7-11 and CF7-15 negative controls were re-run with the production change
stashed; both fail on the unfixed source and pass with the fix (Section 7).

## 3. Canonical lock contract

One rule, applied to every writer that changes the authority a reader
resolves:

- **Readers** (direct merge, approved Main merge, review eligibility, Publish)
  hold the Project row `FOR SHARE`, then read authority. The merge rechecks
  authority *after* the lock (`recheck-edit-authority-under-lock!`,
  `lock-merge-project-row!`), so it observes any writer that committed before
  its lock was granted.
- **Authority-reducing writers** lock every live Project of the Team
  `FOR NO KEY UPDATE`, in `ORDER BY id`, *before* the membership write, and
  hold the locks to commit.

`FOR NO KEY UPDATE` is the narrowest correct mode:

- It conflicts with the reader's `FOR SHARE`, so a parked reader waits for the
  writer, and a writer waits for a parked reader.
- It does **not** conflict with Publishing's `FOR SHARE` Project lock, so the
  writer and Publishing never wait on each other (removes the inversion).
- It does **not** conflict with the `FOR KEY SHARE` a foreign-key check takes,
  so child-row creation keeps working.
- It does **not** conflict with another `FOR NO KEY UPDATE`, so two writers
  that lock the same Team's Projects in the same `ORDER BY id` sequence cannot
  form a cycle.

Lock order is fixed: **Project rows (ascending id) → membership rows →
child-row deletes**. Publishing uses **Project → Organization → grant rows →
review**, which is a prefix-compatible order: the writer never waits on a
membership row while holding a Project row, and Publishing never waits on a
Project row while holding a membership row.

## 4. Changes (production)

File: `backend/src/app/rpc/commands/teams.clj` (only production file changed).

### 4.1 Writer lock, single statement, ascending, no gap

`sql:lock-team-project-rows-for-cleanup` replaced the read-ids-then-lock loop:

```sql
SELECT p.id FROM project AS p
 WHERE p.team_id = ? AND p.deleted_at IS NULL
 ORDER BY p.id ASC
 FOR NO KEY UPDATE
```

One statement removes the window where a Project created between the id read
and the lock loop would be committed outside the lock set. `sql:get-team-project-ids-to-revoke`
was deleted (unused).

### 4.2 Role-demotion writer (`update-team-member-role`)

After the existing permission and role validations, and before the
`mbus/pub!` event and the `team_profile_rel` updates:

```clojure
(let [old-flags (select-keys member [:is-owner :is-admin :can-edit])
      new-flags (get types.team/permissions-for-role role)]
  (when-not (= old-flags new-flags)
    (lock-team-project-rows-for-cleanup! conn team-id))
  ...)
```

Every change of role flags is a reduction for someone: an admin promoting a
member to owner also demotes the caller in the same transaction. A no-op
change takes no lock. `assign-role-flags` always writes all three flags, so the
comparison is exact.

### 4.3 Owner leave-team (`leave-team`)

The Project lock now comes **first** in the owner-transfer branch, before both
membership updates and before `delete-team-rels` (which re-locks the same rows,
a no-op on already-held locks):

```clojure
(lock-team-project-rows-for-cleanup! conn id)   ;; before any membership write
```

This removes the inversion: the writer never holds a membership row while it
waits for a Project row.

### 4.4 Team cleanup (`delete-team-rels` — `delete-team-member`, plain leave)

Unchanged behaviour; the comment now records that the lock is first because the
transaction makes no conflicting write before the deletes.

## 5. Event publication (Stage E)

`mbus/pub!` (`app.msgbus/-pub`) puts the message on an in-memory channel that a
separate IO loop drains into Redis. It is **not** transaction-aware: it does not
wait for commit and is not rolled back. So a `team-role-change` /
`team-membership-change` event can reach a client before, or even instead of, the
committed state.

Impact is bounded: the event only tells a client to re-read; every read goes
through the RPC and the authorization checks, so a premature event cannot grant
authority. It is a UI-consistency issue, not a security defect this task
targets. A transaction-aware `after-commit` publication would need a change to
`app.db` and every caller; that is out of the narrow scope here and is recorded
as a follow-up (Section 10), not implemented.

## 6. Publishing compatibility (Stage G)

Publishing lives only at `40414b719f` and is not in this branch. Reviewed
against that commit, read-only:

- `sql:lock-publish-project` is `FOR SHARE`; CF7 writers use `FOR NO KEY
  UPDATE`. These **do not conflict**, so neither side waits on the other.
- `sql:lock-publish-team-grant` reads `team_profile_rel` `FOR SHARE`; CF7
  writers take the Project rows before touching `team_profile_rel`, so the two
  orders cannot form a cycle.
- Publishing re-runs `check-design-system-publish!` after its locks, so a
  committed demotion is observed the same way the merge observes it.

Consequence: a Publish that already passed its recheck no longer has to worry
about a concurrent demotion *or* the inversion. **Full-RPC Publishing
integration is NOT run here** (Publishing is unmerged) and remains a separate
gate. See Section 10.

## 7. Tests (Stage F) and results

New file: `backend/test/backend_tests/rpc_logos_cf7_team_writer_serialization_test.clj`
(11 tests, 76 assertions).

| ID | What it pins |
| --- | --- |
| CF7-01 | Authorized role-only direct merge succeeds (control) |
| CF7-02 | Authorized approved Main merge succeeds (control) |
| CF7-03 | Direct: demotion committed before the merge → merge fails closed |
| CF7-04 | Approved: demotion committed before the merge → merge fails closed |
| CF7-06 | A writer holding the Team Project rows blocks the merge recheck, which then observes the demotion and fails closed |
| CF7-07 | The writer lock set covers every live Team Project and excludes soft-deleted ones |
| CF7-11 | **TOCTOU:** the demotion blocks on the parked merge; the merge commits first, the demotion second; no stale-authority write |
| CF7-12 | **TOCTOU, approved path:** same as CF7-11 |
| CF7-15 | **Inversion:** Publishing stand-in gets `:granted`, not `40P01`; the owner transfer completes correctly |
| CF7-16 | Owner transfer commits first and leaves a consistent membership set |
| CF7-17 | Role command decisions unchanged (no promote-to-owner by admin, no-op accepted, caller check) |

Negative control (production change stashed):

| Test | Base `911f1f3af0` | CF7 |
| --- | --- | --- |
| CF7-11 | fail: `demote-early=true`, authority gone while parked | pass |
| CF7-15 | fail: Publishing stand-in gets `40P01` | pass |

Regression set (CF7 fix applied):

| Suite | Result |
| --- | --- |
| `rpc-logos-cf7-…` | 11 tests / 76 assertions / 0 failures |
| `rpc-logos-qa1-regression-test` | 12 / 83 / 0 |
| `rpc-logos-cf2-recovery-test` | 11 / 64 / 0 |
| `rpc-logos-cf3-lock-recovery-test` | 6 / 29 / 0 |
| `rpc-logos-cf4-team-revocation-test` | 8 / 50 / 0 |
| `rpc-logos-cf6-unified-authorization-test` | 12 / 72 / 0 |
| `rpc-logos-qa2-conflict-test` | 3 / 34 / 0 |
| `rpc-logos-qa3-adversarial-test` | 11 / 64 / 0 |
| `rpc-logos-branches-test` | 55 / 359 / 0 |
| `rpc-logos-branch-reviews-test` | 19 / 143 / 0 |
| `rpc-logos-main-merge-test` | 16 / 118 / 0 |
| `rpc-logos-main-protection-test` | 15 / 47 / 0 |
| `rpc-logos-cf6-deadlock-probe-test` | expected change: the probe asserts the CF6 deadlock (`40P01`); with CF7 the Publishing stand-in gets `:granted`, so the probe fails. See Section 8. |

## 8. The CF6 deadlock probe now fails on purpose

`rpc_logos_cf6_deadlock_probe_test` is a *defect* probe: it asserts that the
owner `leave-team` and the Publishing stand-in **deadlock**. CF7 removes that
deadlock, so the probe's two failing assertions are the fix working as designed
(`got :granted`). I deliberately did **not** edit the probe in this commit:
CF6's acceptance evidence should stay intact for the record, and the CF7 suite
carries the positive replacement (`cf7-15`). Retiring or inverting the probe is
a follow-up decision for the reviewer.

## 9. Environment limitations (pre-existing, not caused by CF7)

Observed in this environment and reproducible on the pristine base
`911f1f3af0` with CF7 stashed:

- **`th/database-reset` is unusable here.** It runs
  `SET CONSTRAINTS ALL DEFERRED` then deletes every table in
  `information_schema` order. `project_organization_id_fkey` is
  `ON DELETE RESTRICT` and **non-deferrable**, so deferral cannot help and the
  unordered delete of `logos_organization` fails:
  `ERROR: update or delete on table "logos_organization" violates foreign key
  constraint "project_organization_id_fkey"`. Reproduced in a scratch database:
  deferral works only for a child-first order and cannot defer a RESTRICT,
  non-deferrable constraint.
  - Affected suites (all use `th/database-reset`): `rpc-team-test`,
    `rpc-project-test`, `rpc-profile-test`, `rpc-webhooks-test`,
    `rpc-organization-owner-permissions-test`, `rpc-logos-organizations-test`.
  - The Logos suites avoid it with a `TRUNCATE … CASCADE` reset that is order
    independent. That helper is the correct model; fixing `th/database-reset` is
    outside this task and does not touch the schema.
- **`rpc-logos-main-merge-http-test`** starts its server on hardcoded
  `127.0.0.1:5544` and `redis://127.0.0.1:6379/14`, which this environment does
  not serve; it aborts at system build before running any test.
- `bb`, `cljfmt`, and `clj-kondo` are not on `PATH`. Formatting was checked with
  cljfmt 0.15.5 from the local Maven cache (report: all files formatted
  correctly).

No test result was filtered; full output is redirected to files first.

## 10. Permission-writer audit (Stage H) and remaining risk

Writers that change authority and the lock each one takes:

| Writer | Authority change | Project lock |
| --- | --- | --- |
| `delete-team-member` | revokes membership, File/Project grants | yes (cleanup) |
| `leave-team` (owner transfer) | moves owner, revokes membership | **yes, first (CF7)** |
| `leave-team` (plain leave) | revokes membership | yes (cleanup) |
| `update-team-member-role` | reduces/promotes role | **yes, before write (CF7)** |
| `delete-logos-organization-project-grant` / `update-…` | Project grant | `FOR UPDATE OF p` (existing) |
| Reviewer eligibility (`manager?`) | role-based | inherited via the reviewer's `check-edit!` path |

Residual risk, unchanged or out of scope:

1. **Full-RPC Publishing integration** — only the lock protocol was reviewed
   here. A live Publishing branch must re-run its acceptance suite against
   CF7 before integration.
2. **msgbus events are not transactional** (Section 5) — UI consistency only.
3. **Broadly shared advisory file locks** remain, as before CF6; CF7 does not
   touch them.
4. **`rpc_team_test` role/leave coverage** could not run here because of the
   `database-reset` blocker; CF7-16 / CF7-17 cover the same commands through the
   Logos-safe reset. Running `rpc-team-test` under a working reset is required
   before integration.

## 11. Constraints honoured

- No push, no remote change, no amend of pushed commits.
- No schema or migration change; no Publishing source change; no cherry-pick
  across workstreams.
- Primary checkout untouched; work in its own worktree; isolated QA database.
- Only `teams.clj` (production) and the new CF7 test file changed.

## 12. Verdict

The two CF6 defect classes are closed: the role-demotion TOCTOU now serializes
through the Project row locks, and the owner transfer no longer inverts the lock
order against Publishing. CF6 cleanup serialization is preserved. This is an
author-led result; independent security acceptance is required before any
integration. Integration hold; live no-go.

AI-assisted-by: GPT-6
