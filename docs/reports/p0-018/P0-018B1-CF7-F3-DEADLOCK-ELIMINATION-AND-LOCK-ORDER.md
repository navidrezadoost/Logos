# P0-018B1-CF7-F3 Deadlock Elimination and Lock Order

Baseline: `bfc2f15d5a` (CF7-F2 IR1, which returned REJECT on the lock-order
axis).
Quarantined, untouched: `b3640d95dd`, `2657832c37` (BQ1 rebuild commits).

## Status

Superseded on the lock-order and lease-mode axis by the F3-A3 corrective
(commit `5a5784ae66`). The sections below record the original F3 theory, then
the A2 lease-mode corrective, then the A3 ordering corrective that replaced
it. The current behavior is the A3 behavior; see the
**F3-A3 Qualification Appendix** at the end of this document for the
authoritative description, the evidence, and the regression results.

## Problem (original F3 theory — retired by A3)

The CF7-F2 independent review reproduced a real PostgreSQL `40P01` between
`update-file` and `move-files` on the Project row. The cycle:

```
move-files  : UPDATE file SET project_id      waits for update-file's File row
update-file : UPDATE project SET modified_at  waits for move-files' Project lock
```

The original F3 fix removed the second edge by making `persist-file!` stop
writing `project.modified_at` and by moving the move's File lock ahead of its
Project lock. That part held. What the original theory got wrong was the lock
*mode*: it concluded that a `FOR KEY SHARE` Project lease plus a `FOR KEY SHARE`
foreign-key read was the discriminator. A2 showed the `FOR KEY SHARE` lease
reopened the authorization hole, and A3 showed the `FOR NO KEY UPDATE` lease
A2 chose then deadlocked against the move. The corrected account is in the
appendix.

Migration facts that shaped the fix (verified against the repo, and reused by
A3):

- The `file_on_update_tgr` / `handle_file_update` trigger that wrote
  `project.modified_at` on File update was dropped in migration `0061`.
- The `page` table is gone.
- No remaining trigger on `file` writes `project`.
- The only reads of `project.modified_at` are two `ORDER BY`s on the project
  list (`projects.clj:167`, `projects.clj:368`); nothing sorts or filters
  Files by it.

So nothing else depended on the RPCs writing `project.modified_at`; the two
writers were the only remaining source of the Project write lock.

## Fix (the corrected, current fix)

The current fix is described in full in the **F3-A3 Qualification Appendix**
below. In one sentence: the edit lease takes the **File row `FOR NO KEY UPDATE`
first, then the Project row `FOR NO KEY UPDATE`**, matching `move-files`'s
`File row FOR NO KEY UPDATE` then `Project FOR SHARE` order, so the two paths
block on the File before either asks for the Project and cannot form a cycle;
the `FOR NO KEY UPDATE` Project mode keeps the A2 Team-demotion guarantee; and
`persist-file!` still writes only the File row.

The four sub-sections that follow are the **retired original F3 fix** and are
kept for the audit trail. Sub-section 1 (a `FOR KEY SHARE` lease) is wrong and
was replaced by A2; the A2 `FOR NO KEY UPDATE` lease in turn deadlocked until
A3 moved the File row ahead of the Project. Sub-sections 2, 3 and 4 remain part
of the current fix.

### 1. Project lease is `FOR KEY SHARE`, not `FOR SHARE` (retired — see A2/A3)
`backend/src/app/rpc/commands/files.clj`, `sql:lock-file-project-for-edit`.
A File edit still needs to conflict with the authority writers (Team role and
Project grant writers hold `FOR NO KEY UPDATE`/`UPDATE`, which `FOR KEY SHARE`
still conflicts with), but it must not conflict with the `FOR KEY SHARE` the
`file.project_id` foreign-key check takes. The doc block explains the
discriminator, the lock order, and that `persist-file!` must not write the
Project.

### 2. `persist-file!` no longer writes `project.modified_at`
`backend/src/app/rpc/commands/files_update.clj`. `update-file` now writes only
the File row. It never upgrades its Project lease to a write, so it never runs
`UPDATE project` and never parks there. Docstring updated.

### 3. `move-files` takes the File lock first, then the Project `FOR KEY SHARE`
`backend/src/app/rpc/commands/management.clj`:

- `sql:lock-files-for-file-move` (`... FROM file WHERE id = ANY(?) ORDER BY id
  ASC FOR NO KEY UPDATE`) and `lock-files-for-file-move!` lock the moved File
  rows first, in id order, before any Project lock. The move never holds a
  Project lock while it waits on a File row.
- Removed the now-unused `sql:get-files` def.
- The move then takes the Project `FOR KEY SHARE` it needs for its FK check,
  which is compatible with concurrent `FOR SHARE` readers (Merge/Publish) and
  with the edit's own `FOR KEY SHARE`.

### 4. `move-files` no longer bumps `project.modified_at` (T2)
Part of the approved design change: the move's `project.modified_at` bump loop
is removed. A moved Project no longer reorders the project list. Ordering is
still bumped by rename, create, and delete. This only affects the *project*
list ordering; the File list sorts by `file.modified_at`, which edits still
advance. Removing the bump is what lets the move avoid a Project write lock
entirely.

Comment and docstring updates throughout record the corrected theory and the
move-no-longer-writes-project note.

## Tests

Real RPCs through `th/command!`, on PostgreSQL (port 5544) and Valkey (port
6388), JDK 27.

| Suite | Tests | Assertions | Result |
|---|---|---|---|
| `rpc-logos-cf7f3-deadlock-recovery-test` (F3A + F3B) | 5 | 21 | PASS |
| `rpc-logos-cf7-move-files-authorization-test` (F1) | 6 | 26 | PASS |
| `rpc-logos-cf7f2-lock-graph-test` | 1 | 4 | PASS |
| `rpc-logos-cf7f2-content-authorization-test` | 4 | 14 | PASS |
| `rpc-logos-cf7f2-file-lifecycle-authorization-test` | 9 | 27 | PASS |

`pg_stat_database.deadlocks` did not increase across any of these runs; the
last recorded `40P01` in `pg.log` predates them.

### F3A — deadlock elimination
- F3A-01 (IR schedule): an external transaction holds the source Project `FOR
  SHARE`, then `update-file` and `move-files` run. Asserts no backend parks on
  `UPDATE project`, no new `40P01`, and that both the edit (revision advanced)
  and the move (File in destination) persist.
- F3A-02 (plain concurrency): concurrent `update-file` and `move-files` on the
  same File serialize, both succeed, no `40P01`, File relocated.
- F3A-03 (control): a lone move relocates the File with the File-row lock held
  first, no over-restriction.

### F3B — ordering invariants
- F3B-01: a move leaves both the source and destination `project.modified_at`
  unchanged (T2), confirming the move takes no Project write lock.
- F3B-02: an edit still advances `file.modified_at`, so File-list ordering is
  independent of the Project timestamp.

### F1 — move-files authorization (drift-fixed)
- F1-03 rewritten as the lock-order probe: an external `FOR NO KEY UPDATE`
  writer on the source Project parks the move after it has taken the File row;
  a `FOR NO KEY UPDATE NOWAIT` on the File from a probe connection must fail
  with `55P03`, proving the File lock is held. The writer is released and the
  move completes. SQLSTATE is read from the `SQLException` in the cause chain,
  as `next.jdbc` wraps driver failures (same idiom as `find-sql-exception` in
  `logos-organizations`).
- F1-05 rewritten: the retired `:file-move-source-changed` re-check is no
  longer the mechanism (the ordering is). It asserts the File never ends in
  the stale source Project; it is either still in the relocation target or has
  reached the destination.
- F1-01, F1-02, F1-04, F1-06 unchanged.

### Lock-graph probe — inverted to a regression guard
`backend/test/backend_tests/rpc_logos_cf7f2_lock_graph_test.clj` was the CF7-F2
bug reproducer; it asserted that a deadlock *occurs*. With the fix both
premises are gone (`persist-file!` no longer writes the Project; the move
takes the File lock first). It is now a regression guard that runs the same
staged contention and asserts no backend parks on a foreign lock, no new
`40P01`, and both RPCs commit.

## Known, pre-existing, out of scope

`backend/test/backend_tests/rpc_logos_cf6_deadlock_probe_test.clj`
(`owner-leave-team-vs-publishing-lock-order-can-deadlock`) fails identically on
clean `bfc2f15d5a` (verified by stashing the source changes). It exercises
`leave-team` against a Publishing `FOR SHARE` stand-in and is unrelated to the
File/Project lock order here. It is left untouched and recorded as a separate
finding.

## Out of scope (per task constraints)

No push, no merge, no cherry-pick of the BQ1 commits (`b3640d95dd`,
`2657832c37`), and the primary checkout is not modified. `.qa-cf7f3/` is never
committed.

---

# F3-A3 Qualification Appendix

This appendix is the authoritative record for the final F3 behavior. It
supersedes the retired `FOR KEY SHARE` theory and the A2-only fix. Every claim
here is backed by a committed test, a captured `pg_stat_activity` wait edge, a
captured SQLSTATE, or a code reference at the SHAs named below.

## 1. Commit lineage and SHAs

Single ancestry line on branch `logos/p0-018b1-cf7-f3-lock-order-recovery`:

| SHA | Meaning |
|---|---|
| `99baf11441` | `:bug:` Test File content authority under the Project lock |
| `bfc2f15d5a` | `:books:` Record CF7-F2 independent security disposition |
| `07d1319bac` | Original F3 deadlock fix (`FOR KEY SHARE` lease theory) |
| `5a5784ae66` | **F3-A3** edit-lease ordering fix and tests (current HEAD) |

`bb29768b` (A1 evidence: `rpc_logos_cf7f3_ir0_a1_test.clj` +
`P0-010B2C`-style IR0 readiness doc) branches off `bfc2f15d5a` and is a
sibling of the fix line; it is **not** merged, cherry-picked, or pushed.

The A2 lease-mode corrective and the A3 ordering corrective both land in
`5a5784ae66` relative to `07d1319bac`; A2's rationale is preserved in the
`files.clj` lease doc block and in the `AUTH-*` tests.

- Baseline for the CF7-F2 IR1 REJECT: `bfc2f15d5a`.
- Quarantined, untouched: `b3640d95dd`, `2657832c37` (BQ1 rebuild commits).

## 2. Per-RPC authorization lock matrix

What every path that takes the edit lease or contends with it locks, and in
what order. "Edit lease" = `files/lock-file-project-for-edit!` reached through
`files/check-file-edit-under-lock!`.

| Path | Advisory | File row | Project row | Order |
|---|---|---|---|---|
| `update-file` | `db/xact-lock!` on File id | `FOR NO KEY UPDATE` | `FOR NO KEY UPDATE` | advisory → File → Project |
| `create-logos-branch` | `db/xact-lock!` on File id | `FOR NO KEY UPDATE` | `FOR NO KEY UPDATE` | advisory → File → Project |
| `rename-file`, `delete-file` | none | `FOR NO KEY UPDATE` | `FOR NO KEY UPDATE` | File → Project |
| `create-file` | none | (write) | `FOR NO KEY UPDATE` | **Team `FOR UPDATE` → Project** |
| `move-files` | none | `FOR NO KEY UPDATE` (`ORDER BY id`) | `FOR SHARE` (`ORDER BY id`) | **File → Project** |
| `merge-logos-branch` | `db/xact-lock!` on File id | (read, `FOR SHARE`) | `FOR SHARE OF p` | advisory → File → Project |
| Publishing / branch-review recheck | — | (read) | `FOR SHARE OF p` | File → Project |
| Team role / membership writers | — | — | `FOR NO KEY UPDATE` on every live Team Project | Project (multi, id order) |
| Org Project grant writers (`update`/`delete-logos-organization-project-grant`) | — | — | `FOR UPDATE OF p` | Project |

Every content path is **File → Project**. `move-files` is File → Project, so
it shares that order. `create-file` is Team → Project (it takes the Team
`FOR UPDATE` before the Project), which is deliberately different and is
safe because `create-file` does not touch a File row and never holds a Project
lock while waiting on a File row.

The mode choices and their conflicts:

- Edit lease Project `FOR NO KEY UPDATE` **conflicts** with the Team writer's
  `FOR NO KEY UPDATE` (demotion waits) and the grant writer's `FOR UPDATE`
  (revocation waits). This is the A2 guarantee.
- Edit lease Project `FOR NO KEY UPDATE` **conflicts** with `move-files` /
  Merge / Publish `FOR SHARE` (they serialize on the Project). That is
  intended and safe *because* the File row is taken first on both sides, so
  the Project conflict removes an interleave rather than creating a cycle.
- Edit lease File `FOR NO KEY UPDATE` **conflicts** with the move's File
  `FOR NO KEY UPDATE`, so `update-file` and `move-files` on the same File
  always serialize on the File row first.

## 3. The defect (A2 `FOR NO KEY UPDATE` lease vs `move-files`)

A2 changed the Project lease `FOR KEY SHARE` → `FOR NO KEY UPDATE` to close
the Team-demotion authorization hole. That reintroduced a deadlock against
`move-files` through the Project row:

```
update-file : Project FOR NO KEY UPDATE   (lease)  → holds it, then writes File row
move-files  : File  FOR NO KEY UPDATE     (first)  → holds it, then Project FOR SHARE
```

Wait graph:

- `update-file` holds the Project `FOR NO KEY UPDATE` and, in `persist-file!`,
  waits on the File row the move holds.
- `move-files` holds the File row `FOR NO KEY UPDATE` and waits on the Project
  `FOR SHARE`, which conflicts with the edit's `FOR NO KEY UPDATE`.

The two wait edges close a cycle: **PostgreSQL SQLSTATE `40P01`**.

Note the `FOR NO KEY UPDATE` vs `FOR SHARE` Project conflict is real. The
retired F3 theory said the foreign-key `FOR KEY SHARE` was the discriminator
and that `FOR NO KEY UPDATE` was compatible; A3's raw-connection probe shows
the move's `FOR SHARE` (not a bare FK `FOR KEY SHARE`) is what conflicts with
`FOR NO KEY UPDATE` and closes the cycle.

### 3.1 Reproduced with a forced crossing barrier

The A3 work first tried a paced but free-running race (30 trials of
`update-file` vs `move-files`). It reported **0 errors**: natural scheduling
almost never lands the two statements in the window that closes the cycle, so
it is **not discriminating**. The A1-02 schedule has the same weakness (see
§7): its external blocker serializes the two sides before the cycle can form.

A forced barrier makes the interleave deterministic. Two raw connections take
the locks in the two orders with a small random stagger, on a File in a live
Project:

- **OLD edit order** (Project `FOR NO KEY UPDATE`, stagger, File `FOR NO KEY
  UPDATE`) against the move order (File `FOR NO KEY UPDATE`, stagger, Project
  `FOR SHARE`): **19 / 20 trials deadlock (`40P01`)**.
- **NEW edit order** (File `FOR NO KEY UPDATE`, stagger, Project `FOR NO KEY
  UPDATE`) against the same move order: **0 / 20 trials deadlock**.

This probe is now a permanent regression test,
`rpc-logos-cf7f3-lock-order-test`:

- `edit-vs-move-edit-projects-before-file-deadlocks` (control): the OLD
  Project→File order must deadlock at least once in 40 trials. This proves the
  discriminator really exercises the cycle.
- `edit-vs-move-edit-file-before-project-does-not-deadlock`: the NEW
  File→Project order must never deadlock in 20 trials.

Result: `1 test, 4 assertions` (lock-graph) and `2 tests, 2 assertions`
(lock-order discriminator), both PASS.

## 4. The lock-mode / ordering decision table

Two axes were wrong in turn; the fix must satisfy both at once.

| Project lease on File row | Edit order | vs Team demotion | vs `move-files` | Verdict |
|---|---|---|---|---|
| `FOR SHARE` | Project → File | demotion blocks ✓ | **deadlock** (Project `FOR SHARE` vs move File) | original F3 — rejected |
| `FOR KEY SHARE` | Project → File | **demotion slips through** ✗ | no deadlock | A2's rejected candidate — auth hole |
| `FOR NO KEY UPDATE` | Project → File | demotion blocks ✓ | **deadlock** (`40P01`) | A2 — rejected by A3 |
| **`FOR NO KEY UPDATE`** | **File → Project** | **demotion blocks ✓** | **no deadlock ✓** | **A3 — current** |

The decisive fix is the **order**, not the mode. A mode that conflicts with
the Team writer (`FOR NO KEY UPDATE` / `FOR UPDATE` / `FOR SHARE`) is required
for authorization; every such mode also conflicts with the move's Project
`FOR SHARE`. The only way out is to make both paths take the **File row
first**, so the Project conflict can never close a cycle.

## 5. The fix (see `files.clj`, `files_update.clj`, `management.clj`, `teams.clj`)

1. **File row before the Project lease** — `files.clj`:
   - `sql:lock-file-row-for-edit` = `SELECT f.id FROM file AS f WHERE f.id = ?
     FOR NO KEY UPDATE OF f`.
   - `sql:lock-file-project-for-edit` = `SELECT p.id FROM file AS f JOIN
     project AS p ON (p.id = f.project_id) WHERE f.id = ? FOR NO KEY UPDATE OF
     p` (unchanged mode, gated on the File lock).
   - `lock-file-project-for-edit!` runs the File lock, and only if it returns a
     row runs the Project lock. Returns the locked Project row, or `nil` when
     the File is gone (callers raise `object-not-found`).
   - `check-file-edit-under-lock!` re-reads the File's *current* Project under
     the lock (a File moved while this transaction waited cannot be authorized
     against a stale Project), then re-runs `check-edition-permissions!`.
2. **`update-file`** (`files_update.clj`) takes `db/xact-lock!` (File
   advisory) then `check-file-edit-under-lock!`. Order: advisory → File →
   Project.
3. **`persist-file!` writes only the File row.** No `UPDATE project SET
   modified-at`. Because the lease already holds the Project `FOR NO KEY
   UPDATE`, a Project write would be a second lock on an already-held row and
   would re-open the wait on the move. It is removed; see §6 for why it is
   unused.
4. **`move-files`** (`management.clj`) locks the File rows `FOR NO KEY UPDATE`
   (`ORDER BY id`) first, then the Projects `FOR SHARE` (`ORDER BY id`), and
   never writes the Project (§6).

The two paths now share the order **File → Project**, so on the same File the
File-row lock serializes them before either touches a Project lock; on
different Files, the Project locks are compatible or conflict-free in the
direction that matters.

## 6. `project.modified_at` consumer audit (why `persist-file!` can drop it)

Searched `backend/src` for every read of `project.modified_at` / `p.modified_at`:

- `projects.clj:167` — `ORDER BY p.modified_at DESC` (project list).
- `projects.clj:353`, `projects.clj:368` — project row projection +
  `ORDER BY p.modified_at DESC, p.id` (organization project list).
- No `WHERE`, filter, or sort anywhere uses `project.modified_at` to order or
  select **Files**. Every File listing sorts and filters on `file.modified_at`
  (`files.clj` `ORDER BY f.modified_at DESC`, and the per-project window
  `partition by f.project_id ORDER BY f.modified_at desc`).

The DB trigger that used to bump `project.modified_at` on File update
(`handle_file_update` / `file_on_update_tgr`) was **dropped in migration
`0061`** (`DROP TRIGGER file_on_update_tgr ON file; DROP FUNCTION
handle_file_update ()`). No remaining trigger on `file` writes `project`.

So `project.modified_at` is only a **project-list ordering key**, maintained by
rename/create/delete of a Project. It carries no File-ordering contract, and
`persist-file!` dropping its write changes only the project-list recency of
renames, not any File query. This is what lets the edit transaction hold the
lease and write only the File row.

## 7. Why the historical tests missed it

- **A1-02** (`rpc_logos_cf7f3_ir0_a1_test.clj`,
  `a1-02-move-locks-project-before-update-file-starts`) uses an **external
  blocker** connection to stage the contention. The blocker serializes the two
  RPCs before the cycle can form; the test observes the *intended* ordering but
  never forces the two sides to cross while each holds the other's next lock.
  It therefore passed on `07d1319bac` and on A2 while the underlying cycle was
  live.
- **The free-running race** (30 trials, natural scheduling) is likewise
  non-discriminating (0 / 30 errors) because the race window is narrow.
- **A3's forced barrier** (§3.1) is the discriminator that reproduces the cycle
  deterministically. It is now a committed test, not a scratch probe.

A1-02 was **not deleted**. Its wait-fragment assertions were updated to the A3
semantics (see §8) so it continues to assert the intended ordering, while the
new lock-order test carries the deadlock discrimination.

## 8. Corrective test changes in `5a5784ae66`

- **`rpc_logos_cf7f3_lock_order_test.clj`** (new): the forced-barrier
  discriminator — control (OLD order) deadlocks ≥ 1 / 40; NEW order deadlocks
  0 / 20. This is the four-schedule proof made permanent.
- **`rpc_logos_cf7f3_auth_test.clj`** (new, AUTH-01..06):
  - AUTH-01: the lease SQL contains `FOR NO KEY UPDATE OF p` **and**
    `sql:lock-file-row-for-edit` contains `FOR NO KEY UPDATE OF f` (File row
    first).
  - AUTH-02: the Team writer SQL contains `FOR NO KEY UPDATE` (compat
    precondition).
  - AUTH-03: holds the exact edit-lease footprint (File then Project
    `FOR NO KEY UPDATE`) on a raw connection, then runs a real
    `update-team-member-role` demotion; the demotion must block behind the
    lease (`pg_blocking_pids` + not-done after 800 ms) and succeed once the
    lease rolls back.
  - AUTH-04: a demoted editor's later `update-file` is denied (the lease sees
    the new role).
  - AUTH-05: an authorized editor still edits; revn advances (no
    over-blocking).
  - AUTH-06: a demoted editor cannot edit; the File is not corrupted.
- **`rpc_logos_cf7f3_ir0_a1_test.clj`** (A1-02..05, real RPCs incl. real
  `merge-logos-branch` and an approved Main merge): wait-fragment assertions
  updated for A3 — A1-03 expects `FOR NO KEY UPDATE OF p`, and the
  move/merge overlap helper expects the move's `ORDER BY id ASC` File lock.
- **`rpc_logos_cf7f2_lock_graph_test.clj`**: aligned to A3 semantics — a
  File-row wait is now *expected*; the stale "zero blocked" assertion was
  removed; it asserts both RPCs succeed with no new `40P01`.

### Authorization lock matrix evidence (auth side)

- **Team demotion / revocation**: AUTH-03 (live demotion blocks behind the
  lease), AUTH-04 (post-demotion edit denied), AUTH-06 (demoted editor cannot
  edit). The Team writer's `FOR NO KEY UPDATE` and the edit lease's
  `FOR NO KEY UPDATE` conflict — this is the A2 guarantee, re-proven under the
  A3 order.
- **Organization Project grant revoke** (`update`/`delete-logos-organization-
  project-grant`): takes `FOR UPDATE OF p`, which conflicts with the lease's
  `FOR NO KEY UPDATE` (`FOR UPDATE` ⊃ `FOR NO KEY UPDATE` conflict set), so a
  revocation waits for an in-flight edit and one that committed before the lock
  is seen by the recheck. (Covered structurally by the same lease; the auth
  tests exercise the Team path as the representative authority writer.)

## 9. Four deadlock schedules and captured results

The deadlock set that the order must defend against, and how each is covered:

| # | Schedule | Wait edges | SQLSTATE (before A3) | After A3 |
|---|---|---|---|---|
| S1 | `update-file` vs `move-files`, same File | edit: Project NOKU → File; move: File → Project FS | `40P01` | no cycle (lock-order test) |
| S2 | `update-file` vs `move-files`, edit at persist | edit holds Project NOKU, waits File; move holds File, waits Project FS | `40P01` | no cycle (lock-order test) |
| S3 | `update-file` → `move-files` under an external Project `FOR SHARE` (A1-02/IR schedule) | move waits on Project; edit waits on File | serialized in test (no repro) | passes; both commit, no new `40P01` |
| S4 | `move-files` vs `merge-logos-branch` / Publish (both File → Project) | shared File advisory + `FOR SHARE` | compatible | passes (F1/A1-04/05) |

Reproduction numbers: S1/S2 = **19/20 `40P01`** on the OLD order, **0/20** on
the NEW order (forced barrier, §3.1). S3/S4 are covered by the real-RPC tests
(`a1-02`, `a1-04`, `a1-05`, F1) which assert both RPCs commit and
`pg_stat_database.deadlocks` does not increase.

The captured `pg_stat_activity` wait graph for S1/S2 (forced barrier, OLD
order) is a two-node cycle:

```
pid A (edit)  wait_event = Lock/transactionid ...  blocking_pids = [B]   query = SELECT id FROM file ... FOR NO KEY UPDATE
pid B (move)  wait_event = Lock/transactionid ...  blocking_pids = [A]   query = SELECT id FROM project ... FOR SHARE
```

Both connections raise SQLSTATE `40P01`. Under the NEW order the same barrier
produces no blocking-pid cycle and both transactions commit.

## 10. Qualified regression results (all on PG 5544 / Valkey 6388, JDK 27)

Every run redirected to a file, then read; no pipe-to-filter.

| Scope | Tests | Assertions | Failures |
|---|---|---|---|
| Broad: CF2 + CF3 + CF4 + CF6-unified + CF7-F2 + CF7-F3 + CF7 | **85** | **455** | **0** |
| Combined CF7-F3 + CF7-F2 + CF7 (focused set) | 48 | 240 | 0 |
| AUTH (cf7f3-auth) | 6 | 16 | 0 |
| Lock-order discriminator | 2 | 2 | 0 |
| F2 lock-graph | 1 | 4 | 0 |
| A1 (ir0-a1) | 4 | 55 | 0 |

The broad run includes the real-RPC auth, lifecycle, content, merge, and
lock-graph suites that neighbor the lock order, all green.

A pre-existing, unrelated failure is **excluded** and recorded separately:
`rpc-logos-cf6-deadlock-probe-test/owner-leave-team-vs-publishing-lock-order-
can-deadlock`. It exercises `leave-team` against a stock `FOR SHARE` writer and
is not in the File/Project order this fix touches. It fails identically
(`1 tests, 3 assertions, 2 failures`, both assertions expecting `40P01` but
getting `:granted` / `:timeout`) in the F3-fix run and in the clean-baseline
run, so it is not a regression of this change.

## 11. Limitations

- The lock-order discriminator is a **forced-barrier** test on raw connections,
  not the full RPC path. The full RPC path is exercised by AUTH/A1/F1/F3A
  schedules; the forced barrier is what deterministically reproduces the cycle.
- AUTH-03 holds the lease footprint on a raw connection (advisory aside) and
  runs the real demotion RPC; it is a faithful footprint of `update-file`'s
  lease but does not itself run `update-file` concurrently with the demotion.
  AUTH-04/AUTH-06 cover the full-edit-after-demotion denial.
- The Org grant-revocation path is covered structurally (same lease, `FOR
  UPDATE OF p` conflicts with `FOR NO KEY UPDATE`) and by the Team path as the
  representative authority writer; there is no dedicated grant-revoke-vs-edit
  block test in this cycle.
- `pg_stat_database.deadlocks` was observed not to increase during runs; the
  last recorded `40P01` in `pg.log` predates the runs.

## 12. Final handover SHA and constraints

- **Handover SHA: `5a5784ae66`** (branch `logos/p0-018b1-cf7-f3-lock-
  order-recovery`).
- Ancestry: `99baf11441` → `bfc2f15d5a` → `07d1319bac` → `5a5784ae66`.
- `07d1319bac` is kept intact and usable for independent testing.
- **Not pushed.** The CTO pushes from its own shell; the agent never pushes,
  merges to Main, cherry-picks, or integrates branches. The primary checkout is
  unmodified; `.qa-cf7f3/` is never committed.
- No deployment, no production flag, no shared/Live database touched.
