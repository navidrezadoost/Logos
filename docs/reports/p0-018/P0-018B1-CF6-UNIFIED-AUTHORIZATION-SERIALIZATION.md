# P0-018B1-CF6 — Unified Authorization Serialization

- Branch: `logos/p0-018b1-cf6-unified-authorization-serialization`
- Worktree: `/home/navidrezadoost/logos-wt/p0-018b1-cf6`
- Cut from: `8ad9db4b57` (CF4 production candidate — the baseline)
- Rejection that governs this pass: `f416f1688c` ("Reject standalone merge
  authorization bypass"), which addended the CF4-IR2 test with the A4/B6
  barriers and rewrote the CF4-IR2 report to REJECT.
- Reference for the deadlock analysis: `2a5b010033` (CF5 diagnostic).
- Publishing compatibility reference: `40414b719f2d4ceccc673d026b467b451b7d1476`
  (a **separate branch**, not in this baseline; see §6).
- Owner: Deepseek · Independent Reviewer: GapGPT
- Status: **COMPLETE — candidate for independent review.**
  - Integration: **HOLD.** Security: **not accepted** on self-testing alone.
  - Live: **NO-GO.**

---

## 1. The defect

The independent reviewer rejected CF4 (`8ad9db4b57`) because its Project-row
serialization only covered **Organization** Projects. A **standalone**
(non-Organization) Team Project had no shared Project lock on the merge side,
and its Team cleanup only locked Projects that carried an explicit
`project_profile_rel` grant. Two gaps followed:

1. **Merge side.** `recheck-edit-authority-under-lock!` and the approved-merge
   recheck took the Project `FOR SHARE` **only** when `(:organization-id
   project)` was set. On a standalone Project the recheck re-read the grant
   with no row lock, so a cleanup could commit a revocation after the recheck
   and before `execute-merge!` persists.
2. **Cleanup side.** `lock-team-project-rows-for-cleanup!` selected Project ids
   through `project JOIN project_profile_rel`. A Project where the departing
   member held only a Team or File grant (not a Project grant) was never
   locked, so the cleanup never blocked a merge on that Project.

Result: **merge passes the final authorization recheck → blocks on a
working-file row → Team cleanup commits the executor's revocation → the merge
resumes and writes content plus a ledger row under stale authority.**

## 2. Stage A — reproduction confirmed (pristine baseline)

The committed A4/B6 tests from `f416f1688c` were run against `8ad9db4b57`
unchanged. They assert the merge **succeeds** (`status "ok"`, revn increments,
one ledger row) even though the executor was fully revoked inside the
window. Result: **2 tests / 37 assertions / 0 failures** on the baseline —
the bug is present and deterministic.

## 3. Stage B — authorization-source matrix

The merge authorizes through `check-edition-permissions!`, which resolves
`sql:file-permissions` as a UNION of three arms:

| arm | source | standalone Project | Organization Project |
|-----|--------|--------------------|----------------------|
| file | `file_profile_rel` (requires Team membership) | yes | no (org path overrides) |
| team | `team_profile_rel` membership | yes | no (org path overrides) |
| project | `project_profile_rel` (requires Team membership) | yes | explicit grant only |

Every standalone arm depends on **Team membership** and/or Team-scoped grant
rows. Therefore a Team cleanup that removes the membership revokes **all**
of them at once, on **any** Project of the Team. The cleanup can only be made
safe if it serializes on **every** Project of the Team, not only on Projects
with a Project grant.

`perms/get-project-for-file` (`SELECT p.* FROM project JOIN file ON …`) returns
the Project row for a standalone file too, so a Project-row lock is available
on both paths.

## 4. Stage C/D — serialization strategy and deadlock analysis

Chosen mechanism (mirrors CF4's proven Project-row lock, extended to the
standalone path):

1. **Merge side** — `logos/lock-merge-project-row!` takes a shared Project
   lock for **any** Project (Organization via `sql:lock-project-row-for-merge`,
   standalone via the new `sql:lock-project-row-for-merge-any`). Both call
   sites use it: `recheck-edit-authority-under-lock!` and the approved-merge
   recheck in `logos_branch_reviews.clj`.
2. **Cleanup side** — `sql:get-team-project-ids-to-revoke` now selects **every**
   live Project of the Team (`WHERE p.team_id = ? AND p.deleted_at IS NULL
   ORDER BY p.id ASC`), with no `project_profile_rel` join. The cleanup locks
   each `FOR NO KEY UPDATE`, ordered by id.

Mode choice: `FOR SHARE` (merge) conflicts with `FOR NO KEY UPDATE` (cleanup)
and with `FOR UPDATE` (grant writers), so whichever side reaches the Project
row first makes the other wait until it commits. `FOR NO KEY UPDATE` is the
narrowest cleanup lock: it does not block the `FOR KEY SHARE` that an FK check
takes on new child rows, so unrelated creation keeps working during cleanup.

Row-lock matrix, verified empirically on PostgreSQL 15.20:

| held \ requested | FOR SHARE | FOR NO KEY UPDATE | FOR UPDATE |
|------------------|-----------|-------------------|------------|
| FOR SHARE        | compatible | **conflict**     | **conflict** |
| FOR NO KEY UPDATE| **conflict** | **conflict**    | **conflict** |
| FOR UPDATE       | **conflict** | **conflict**    | **conflict** |

Lock ordering within this baseline:

- merge: file advisory → Project (shared)
- cleanup: Project (no-key-update), ordered by id
- leave-team: Team row → Project (via cleanup)

The three sequences share only Project rows, and the merge never takes a Team
row, so no cycle forms inside the baseline. The cleanup sorts by id and the
merge locks a single Project, so concurrent cleanups and merges cannot form an
ABBA cycle on shared Projects.

## 5. Stage E — minimal fix

- `backend/src/app/rpc/commands/teams.clj`
  - `sql:get-team-project-ids-to-revoke` → every live Project of the Team.
  - `lock-team-project-rows-for-cleanup!` → `[conn team-id]` (dropped the now
    unused `profile-id`), locks each Project `FOR NO KEY UPDATE`, ordered by id.
- `backend/src/app/rpc/commands/logos_branches.clj`
  - new `sql:lock-project-row-for-merge-any` (Project row of any scope,
    `FOR SHARE`).
  - new `lock-merge-project-row!` — locks via the Organization variant when
    `:organization-id` is set, else the standalone variant.
  - `recheck-edit-authority-under-lock!` — calls `lock-merge-project-row!`
    instead of the Organization-only conditional.
- `backend/src/app/rpc/commands/logos_branch_reviews.clj`
  - the approved-merge recheck calls `logos/lock-merge-project-row!` instead of
    the Organization-only inline lock.

No schema change. Organization behavior is unchanged: Organization Projects
still take the same lock through the same SQL. Standalone Projects gain the
same serialization. Publishing is unaffected (it does not participate in this
baseline; see §6).

## 6. Publishing compatibility (CF6-11 / CF6-12)

Publishing (`40414b719f`, branch `logos/p1-004b2-sf2-f1-publish-auth-serialization`)
is **not** in baseline `8ad9db4b57`; it branched from `d7d79b43cf`. Its
`teams.clj` predates CF4 and has **no** cleanup lock at all, and its publish
RPC does not exist in this tree. Publishing tests cannot run here.

Source-graph analysis against `40414b719f`:

- Publishing's `publish-tx` order is Project `FOR SHARE` → `team_profile_rel`
  `FOR SHARE` → …
- Baseline `leave-team` (owner reassignment) order is `team_profile_rel`
  `UPDATE` → cleanup Project `FOR NO KEY UPDATE`.

When the departing owner is also the publisher, the two orders form an ABBA
cycle and PostgreSQL raises `40P01`. This is a **Unified Integration** concern
(Publishing merge + CF6), **not** a regression introduced by CF6: the cycle
predates CF6 and is latent on the baseline's `leave-team` path. A faithful
stand-in for Publishing's lock order against the real `leave-team` RPC
reproduces `40P01` deterministically on PG 15.20 (see
`rpc_logos_cf6_deadlock_probe_test.clj`, 1 test / 3 assertions / 0 failures).

CF6 does not make this worse: the merge and the cleanup serialize on the
Project row without adding a Team-row lock on the merge path. The
`leave-team` ↔ Publishing cycle must be resolved at Unified Integration, not
by weakening CF6.

## 7. Stage F — adversarial tests

New suite `backend/test/backend_tests/rpc_logos_cf6_unified_authorization_test.clj`
(standalone Project, three principals: owner/executor for the direct path,
owner/requester/reviewer for the approved path):

| id | case | baseline | fixed |
|----|------|----------|-------|
| CF6-01 | control: authorized standalone merge commits | pass | pass |
| CF6-02 | revocation fully committed, then merge → not-found | pass | pass |
| CF6-03 (A4) | hold target file `FOR UPDATE`; cleanup must block on Project `FOR SHARE` until merge commits | **FAIL** | pass |
| CF6-04 | same barrier, no revocation → merge commits (parking control) | pass | pass |
| CF6-05 | cleanup holds Project first; merge recheck observes revocation → fails closed | **FAIL** | pass |
| CF6-06 | control: approved merge commits | pass | pass |
| CF6-07 | revoke executor → closed | pass | pass |
| CF6-08 | demote reviewer → closed | pass | pass |
| CF6-09 | revoke unrelated requester → reviewer still merges | pass | pass |
| CF6-10 (B6) | hold Main file `FOR UPDATE`; cleanup must block until approved merge commits | **FAIL** | pass |
| CF6-13 | cleanup lock selection covers every Project of the Team | pass | pass |
| CF6-14 | no authority survives a committed cleanup | pass | pass |

**Discriminating result.** On pristine `8ad9db4b57` the suite reports
**12 tests / 72 assertions / 5 failures** — exactly CF6-03, CF6-05, CF6-10
fail, and the controls pass. On the fixed tree: **12 tests / 72 assertions /
0 failures**.

The baseline failure text is the proof of defect:

- CF6-03/CF6-10: `the cleanup blocks on the Project row … expected (false?
  cleanup-early) actual (not (false? true))` — on baseline the cleanup
  **completes** while the merge is parked.
- CF6-05: the merge returns `:status "ok"` with a ledger row **after** the
  executor's authority was deleted — stale-authority write.

## 8. Stage G — regression qualification (fixed tree)

| suite set | result |
|-----------|--------|
| CF6 standalone suite | 12 / 72 / 0 |
| deadlock probe | 1 / 3 / 0 |
| CF6-01…14 + branches, branch-reviews, CF2, CF3, CF4, component-merge, main-merge, native-library-merge, qa2, qa3, team (13 namespaces) | **261 / 1672 / 0** |
| `rpc-logos-main-merge-http-test` (real Undertow, env-overridden isolated DB/Redis/port) | 6 / 79 / 0 |

### Tests that cannot run in this environment

- `rpc-logos-branch-reviews-http-test` — hardcodes `postgresql://127.0.0.1:5544`
  and `redis://127.0.0.1:6379/13` with **no** env override; that host is dead
  here. Fails with `Connection refused` (environment), unrelated to code.
- `rpc-logos-organizations-test` — fails on its **first** operation with
  `logos_organization` ↔ `project` FK during `database-reset`
  (`SET CONSTRAINTS ALL DEFERRED`). Reproduced **identically on pristine
  `8ad9db4b57`** with byte-identical fixtures, so it is a pre-existing
  environment/config limitation, not a CF6 regression.

## 9. Findings for the independent reviewer

- **F1 (TOCTOU fully closed, not residual; earlier draft was wrong).** An
  earlier draft of this report claimed a narrow residual. That claim was
  incorrect, and this section corrects it. A row lock taken inside a
  `db/tx-run!` holds until that transaction commits; both sides hold their
  Project lock to commit, and the deletion the cleanup performs commits
  together with its `FOR NO KEY UPDATE` release. There are exactly two
  orderings, and both are closed:
  1. **Cleanup locks the Project first.** The merge blocks at `FOR SHARE` in
     `recheck-edit-authority-under-lock!` (the lock is acquired before the
     grant re-read). The cleanup commits its revocation and releases. The
     merge then acquires `FOR SHARE` and re-reads the grant, observes the
     revocation, and fails closed, writing nothing. Covered by CF6-05 (passes
     on the fixed tree; fails on the baseline).
  2. **Merge locks the Project first.** It holds `FOR SHARE` from its recheck
     through `execute-merge!` and `persist-file!` to its own commit. The
     cleanup blocks on `FOR NO KEY UPDATE` until the merge commits, so the
     revocation cannot commit inside the merge's persist window. Covered by
     CF6-03 and CF6-10 (the cleanup-early assertion is `false`).
  The standalone defect the reviewer rejected is the class of orderings where
  the merge wrote after a revocation committed with **no** Project lock
  contention; that class is now zero on the standalone path.
- **F2 (Unified Integration deadlock).** The `leave-team` ↔ Publishing cycle
  (§6) is real and must be resolved when Publishing merges in. CF6 does not
  introduce it and does not fix it.
- **F3 (no schema change).** CF6 is data + query only; migrations are
  untouched.

## 10. Deliverables

- Source: `teams.clj`, `logos_branches.clj`, `logos_branch_reviews.clj` (§5).
- Tests: `rpc_logos_cf6_unified_authorization_test.clj`,
  `rpc_logos_cf6_deadlock_probe_test.clj`.
- This report.

**Verdict: candidate complete. Independent review required before acceptance.
Integration HOLD. Live NO-GO.**
