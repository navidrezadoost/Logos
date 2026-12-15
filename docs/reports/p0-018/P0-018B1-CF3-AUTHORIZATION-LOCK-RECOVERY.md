# P0-018B1-CF3 — Project Lock Recovery (Authorization Lock Correctness)

- Branch: `logos/p0-018b1-cf3-project-lock-recovery`
- Worktree: `/home/navidrezadoost/logos-wt/p0-018b1-cf3`
- Baseline (CF2): `69c01e251e17095902aa0514981ecef4c5739067`
- CF2 IR2 rejection evidence: `27152a4733e8768e1c9652ca2af1e1bcd196b093`
- SF2-F1 compatibility target: `40414b719f2d4ceccc673d026b467b451b7d1476`
  (IR1 review `337bbd756b`)
- Owner: Deepseek · Independent Reviewer: GapGPT
- Status: **COMPLETE**
  - The Project lock that CF2 claimed to hold is now actually held, and it is
    a shared lock, not an exclusive one.
  - The bypass window that CF2's regressions could not see is closed and is
    now covered by tests that force the interleaving at the Project row lock.
  - The cross-workstream deadlock is eliminated and the window in which it
    could occur is qualified (§6).
  - All seven CF2/QBASELINE regression suites pass unchanged (101 tests, 675
    assertions, 0 failures) and the six new CF3 cases pass (29 assertions).

This pass **supersedes one specific claim** in
`docs/reports/p0-018/P0-018B1-CF2-AUTH-VARIANT-RECOVERY.md`: that CF2's
`sql:lock-project-row-for-merge` closed the authorization TOCTOU window. It did
not (§2). The CF2 acceptance report itself is **not edited**; this report is
the correction of record for that claim.

---

## 1. What was wrong (CF2 → CF3)

CF2 added a Project row lock before the final authorization recheck, believing
it would serialize against the grant writer. IR2 rejected the result because
the bypass was still reachable. Re-reading the diff at
`27152a4733e8768e1c9652ca2af1e1bcd196b093` shows two independent defects:

### D1 — The lock was not actually taken

CF2's `sql:lock-project-row-for-merge` read:

```sql
SELECT p.id FROM project AS p
  JOIN logos_organization AS o ON (o.id = p.organization_id)
 WHERE p.id = ?               -- no FOR ... OF clause
```

The function was named and documented as a "Project row lock", but the SQL
contains **no locking clause**. It is an ordinary MVCC snapshot read. It takes
no row lock, so:

- It never serialized with the grant writer's real `FOR UPDATE OF p` on
  `projects.clj`. A demotion could commit in the gap and the recheck would read
  whichever snapshot the statement happened to see.
- A plain MVCC read can return an older committed snapshot; it does not force
  a fresh read of the grant row, so it cannot guarantee the recheck sees a
  demotion that committed after the statement's snapshot was taken. The window
  CF2 said it closed was still open.

The CF2 regressions (R1-A..R1-F) block the merge on its **own File advisory
lock**, which is taken *before* the Project recheck. They therefore observe a
merge that is already authorized and already waited; they never force the
demotion to land in the window between "edit check" and "Project recheck", so
they pass regardless of whether the Project lock is real. That is the blind
spot this pass closes.

### D2 — The lock mode, had it been real, would deadlock with Publishing

If D1 had used the obvious fix, `FOR UPDATE OF p`, it would form a
wait-for cycle with the SF2-F1 Publishing workstream (§6). The correct mode is
`FOR SHARE OF p`.

---

## 2. Root cause and the correction

The correction is deliberately small and localized to the merge engine:

`backend/src/app/rpc/commands/logos_branches.clj`
- `sql:lock-project-row-for-merge` now ends with `FOR SHARE OF p`. The
  docstring explains why a shared lock (not `FOR UPDATE`) is required and names
  the Publishing deadlock it avoids.
- `recheck-edit-authority-under-lock!` docstring rewritten to describe the
  shared-lock semantics precisely.

`backend/src/app/rpc/commands/logos_branch_reviews.clj`
- The approved-merge comment at `merge-approved-review` no longer calls the
  Project lock "which the merge does not hold"; it now describes the shared
  lock, the grant-writer conflict, and the SF2-F1 compatibility reason.

Both call sites were already present and already call the function; only the
SQL string and the prose changed. Both are guarded by the same
`(when (:organization-id project) …)` condition — standalone (non-Organization)
files take no Project lock, exactly as before.

```sql
SELECT p.id
  FROM project AS p
  JOIN logos_organization AS o ON (o.id = p.organization_id)
 WHERE p.id = ?
 FOR SHARE OF p
```

Why `FOR SHARE OF p` closes the window (confirmed against a real PostgreSQL —
see §4):
- The grant writer (`update`/`delete-logos-organization-project-grant` in
  `projects.clj`) takes `FOR UPDATE OF p` on the same `project` tuple.
- A grant writer's `FOR UPDATE` blocks while any `FOR SHARE` holder on that
  tuple holds it, and a `FOR SHARE` blocks while a `FOR UPDATE` is pending in
  front of it. One side always commits first.
- So after `FOR SHARE OF p` returns to the merge, a recheck on the same
  transaction reads the newest committed grant. A demotion that committed
  before the lock was granted is observed and the merge fails closed
  (`not-found`, via `check-edition-permissions!` / `check-edit!`).

---

## 3. Bugs found while building the coverage (and fixed)

The first version of the new tests used `db/run!` to perform demotions and the
grant-writer barrier. `db/run!` (`app.db`) uses the pooled Hikari connection
with `autoCommit=true`; it does **not** open a transaction. Consequences, all
found and corrected in the test layer:

- A `SELECT ... FOR UPDATE` executed through `db/run!` releases its row lock the
  instant the statement returns. It can never be observed blocking, so a
  "merge wins" test built on it would be a false positive. The tests now use a
  real `BEGIN`/`COMMIT` on a dedicated pooled connection (`open-conn` +
  `demote!` / explicit `BEGIN` for the writer barrier).
- A dropped grant row read through next.jdbc comes back with **hyphenated**
  keys (`:can-edit`, `:is-owner`, `:is-admin`), not `:can_edit`. An assertion
  reading `:can_edit` silently saw `nil`. Fixed with a `grant-row` helper and
  documented key shape.

These are test-layer corrections only; no production behavior depends on them.

---

## 4. Verified against a real PostgreSQL

Real-PostgreSQL probes (isolated instance, `127.0.0.1:25444`) against the
actual `project` / `logos_organization` / `logos_branch_review` schema:

| Holder mode          | Grant writer (`FOR UPDATE OF p`) | Result                               |
|----------------------|----------------------------------|--------------------------------------|
| `FOR UPDATE OF p`    | (intended CF2 fix)               | **`40P01` deadlock** vs Publishing   |
| plain `SELECT`       | (actual CF2 code)                | locked nothing; window stays open    |
| `FOR SHARE OF p`     | `FOR UPDATE OF p`                | writer blocks, no deadlock           |

All four probes are two-session `psql` runs on a scratch `project` / `rev`
schema, re-run for this report on a fresh isolated PostgreSQL 15. Each prints
whether the second session hit `lock timeout` / `deadlock`.

**Probe A — `FOR SHARE` serializes the grant writer (the fix works):**

```
s1: BEGIN; SELECT * FROM project WHERE id=1 FOR SHARE; SELECT pg_sleep(3); COMMIT;
s2: BEGIN; SET LOCAL lock_timeout='1000ms';
    SELECT * FROM project WHERE id=1 FOR UPDATE; COMMIT;
=> s2: ERROR: canceling statement due to lock timeout; while locking tuple
   (project tuple). The FOR SHARE holder blocks the FOR UPDATE writer. ✔
```

**Probe B — plain `SELECT` (CF2's real code) is inert:**

```
s1: BEGIN; SELECT * FROM project WHERE id=1; SELECT pg_sleep(3); COMMIT;
s2: BEGIN; SET LOCAL lock_timeout='1000ms';
    SELECT * FROM project WHERE id=1 FOR UPDATE; COMMIT;
=> s2: granted, no timeout. The plain SELECT holds no lock. ✗ (window open)
```

**Probe C — `FOR UPDATE` merge deadlocks with Publishing-style `FOR SHARE`:**

```
merge  : BEGIN; lock rev FOR UPDATE;     sleep; lock project FOR UPDATE; COMMIT;
publish: BEGIN; lock project FOR SHARE;  sleep; lock rev FOR SHARE;      COMMIT;
=> one side: ERROR: deadlock detected (40P01). ✔ (the rejected alternative)
```

**Probe D — `FOR SHARE` merge forms no cycle with Publishing's `FOR SHARE`:**

```
merge  : BEGIN; lock rev FOR UPDATE;     sleep; lock project FOR SHARE; COMMIT;
publish: BEGIN; lock project FOR SHARE;  sleep; lock rev FOR SHARE;     COMMIT;
=> both commit, no deadlock. ✔ (the chosen mode)
```

---

## 5. New coverage — `backend/test/backend_tests/rpc_logos_cf3_lock_recovery_test.clj`

Six cases. Each assertion reads persisted state (`file`/`file_data`
snapshots, `logos_branch_merge` ledger rows, `project_profile_rel` grant rows),
never only the RPC response. Determinism comes from PostgreSQL lock semantics:
a helper transaction holds `FOR SHARE OF p` (the exact statement the merge
runs) while a writer in its own transaction takes `FOR UPDATE OF p`.

| Case | Scenario | Path | Asserts |
|------|----------|------|---------|
| C1 | demotion **commits before** the merge | direct merge | denied; target revn/content unchanged; no ledger row; demotion persisted |
| C2 | merge holds the shared lock; writer waits | direct merge | `FOR UPDATE` writer blocked behind `FOR SHARE`; then authorized merge persists (`Card v2`) |
| C3 | executor demoted before lock | approved Main | denied; Main unchanged; no ledger row; demotion persisted |
| C3b | approved path takes the same shared lock | approved Main | writer blocked; then authorized Main merge persists |
| C4 | reviewer demoted before lock | approved Main | `manager?` (`is-owner OR is-admin`) now false; denied; Main unchanged |
| C5 | commit ordering | direct merge | writer not yet granted while holder holds; `:holder-released` precedes `:grant-locked`; merge then persists |

C1/C3/C4 prove the **revocation-wins** direction through the recheck under the
shared lock. C2/C3b/C5 prove the **merge-wins** direction and that the shared
lock serializes the grant writer without deadlocking.

Result: **6 tests, 29 assertions, 0 failures.**

`cljfmt check` clean; `clj-kondo` 0 errors (7 cosmetic `redundant-let`
warnings from the readable nested `let` layout of the deftests).

---

## 6. Cross-workstream deadlock with SF2-F1 Publishing — qualified

The SF2-F1 Publishing workstream (not present in this checkout; analysed from
the SF2-F1 target `40414b719` / IR1 review `337bbd756b`) acquires Project and
peer rows with `FOR SHARE`, specifically **Project `FOR SHARE` → Organization
`FOR SHARE` → grant rows `FOR SHARE` → review `FOR SHARE` → File advisory**.

`FOR SHARE` is compatible with `FOR SHARE`: two `FOR SHARE` holders never
block each other. Therefore:

- **Merge lock = `FOR SHARE` (this pass):** the merge holds a *shared* Project
  row. Publishing also holds a *shared* Project row. They do not conflict on
  the Project row, so neither can wait-for the other's Project row. No cycle
  through the Project row exists.
- **Merge lock = `FOR UPDATE` (would have been the naive fix):** the merge
  would hold an *exclusive* Project row. Publishing holding `FOR SHARE` on that
  same row must wait for the merge; meanwhile the merge holds the File advisory
  lock that Publishing needs after its Project/peers, and Publishing holds a
  Project lock the merge needs to finish. That is a wait-for cycle → `40P01`.
  This is exactly the failure the shared mode avoids, verified in §4.

The merge's other locks stay as before: review row `FOR UPDATE` (approved path
only), then sorted File advisory locks, then the Project row `FOR SHARE`. The
grant writer takes only the Project row / grant-row locks, so review → files →
project and the grant writer's single-row order never invert.

Qualification: the SF2-F1 cycle analysis is based on the recorded SF2-F1 lock
order and PostgreSQL `FOR SHARE`/`FOR UPDATE` conflict rules; the SF2-F1 code
is not in this checkout. This pass makes **no** SF2-F1 production change and
touches none of its files. The compatibility claim is bounded to "the merge no
longer takes an exclusive Project row, so it cannot be the exclusive side of
the cycle."

---

## 7. Authorization sources audited

The recheck must observe **every** source the permission functions read:

- **Organization Project** (the locking path): `perms/get-organization-project-permissions`
  → `project_profile_rel` (direct grant) gated on `logos_organization.status =
  'active'`. The merge locks the `project` row with `FOR SHARE`; the grant
  writer takes `FOR UPDATE OF p` then mutates `project_profile_rel`. The grant
  row is re-read after the lock, so a committed demotion is seen. ✔
- **Standalone file** (no Project lock): `bfc/get-file-permissions` reads native
  `profile_rel` grants. No Organization grant writer exists for these, so the
  CF2 window does not apply and no Project lock is taken. ✔

### Residual gaps recorded, not fixed in this pass

The CTO directed a **narrow** lock-recovery pass, not a grant-writer redesign.
Two writers still mutate grants **without** taking the Project row lock, so the
shared lock does not serialize against them:

- **F2 — Team cleanup:** `delete-team-rels` (`teams.clj`, ~line 875) deletes
  `project_profile_rel` rows without the Project row lock. A team-removal
  demotion that lands inside the window is not ordered by the merge lock.
- **F3 — Organization status writers:** transitions that set
  `logos_organization.status` away from `active` are not serialized by the
  Project row lock. The recheck will still read the committed status, but the
  grant writer's row-lock ordering does not cover it.

Both are documented here for the follow-up pass (a grant-writer/status-writer
redesign under the same shared-then-recheck discipline). They do not reopen
the specific defect IR2 rejected — that defect was that the Project lock was
**never taken at all** for the primary grant-writer path, which is now fixed.

---

## 8. M1 Variant correction — preserved, not changed

The CF2 M1 fix (`effective-variant`, `merged-component-field`) is not touched
by this pass. The full native component-merge suite —
`rpc-logos-component-merge-test`, which exercises the plain-over-variant path —
passes unchanged at **47 tests / 277 assertions / 0 failures**, identical to
the CF2 baseline. A P2 preview follow-up noted in CF2 remains a follow-up; it
does not affect this pass.

---

## 9. Regression evidence

Each suite was run against a fresh disposable database
(`penpot_cf3_qa1`, and `penpot_cf3_http_qa2` for the HTTP suite) on the
isolated PostgreSQL (`:25444`) and Valkey (`:26391`).

| Suite | Baseline | CF3 | Match |
|-------|----------|-----|-------|
| `rpc-logos-component-merge-test`         | 47 / 277 / 0 | 47 / 277 / 0 | ✔ |
| `rpc-logos-native-library-merge-test`    | 11 / 74 / 0  | 11 / 74 / 0  | ✔ |
| `rpc-logos-main-merge-http-test`         |  6 / 79 / 0  |  6 / 79 / 0  | ✔ |
| `rpc-logos-qa1-regression-test`          | 12 / 83 / 0  | 12 / 83 / 0  | ✔ |
| `rpc-logos-qa2-conflict-test`            |  3 / 34 / 0  |  3 / 34 / 0  | ✔ |
| `rpc-logos-qa3-adversarial-test`         | 11 / 64 / 0  | 11 / 64 / 0  | ✔ |
| `rpc-logos-cf2-recovery-test`            | 11 / 64 / 0  | 11 / 64 / 0  | ✔ |
| **CF2 regression total**                 | **101 / 675 / 0** | **101 / 675 / 0** | ✔ |
| `rpc-logos-cf3-lock-recovery-test` (new) | —            |  6 / 29 / 0  | new |

The HTTP suite was configured through its own env overrides
(`PENPOT_P013C_HTTP_*`) and its `isolated-runtime-identity` check confirms it
ran against `penpot_cf3_http_qa2`, not a default database.

---

## 10. Acceptance against the CTO directive

| Criterion | Result |
|-----------|--------|
| The bypass is closed | ✔ `FOR SHARE OF p` is a real lock; recheck observes committed demotions (C1/C3/C4) |
| Both merge paths qualified | ✔ direct merge (C1/C2/C5) and approved Main merge (C3/C3b/C4) |
| Cross-workstream deadlock eliminated | ✔ shared mode has no cycle with Publishing's `FOR SHARE`; the `FOR UPDATE` cycle is reproduced only as the rejected alternative (§6) |
| QA3 / CF2 regressions green | ✔ 101 / 675 / 0, identical to baseline |
| M1 correction preserved | ✔ component suite 47 / 277 / 0 |

---

## 11. Change inventory

Production (merge engine only):

- `backend/src/app/rpc/commands/logos_branches.clj`
  - `sql:lock-project-row-for-merge`: `FOR SHARE OF p`; docstring rewritten.
  - `recheck-edit-authority-under-lock!`: docstring rewritten.
- `backend/src/app/rpc/commands/logos_branch_reviews.clj`
  - approved-merge locking comment rewritten (no code change at the call site).

Tests:

- `backend/test/backend_tests/rpc_logos_cf3_lock_recovery_test.clj` (new).

Docs:

- this report.

Not touched (by directive): SF2-F1 production, GapGPT evidence branches,
P0-019B, P0-020B / primary checkout, migrations, feature flags. No push, merge,
deploy, migrate, or flag change was performed from this worktree.
