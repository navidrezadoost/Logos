# P0-018B1-CF4 — Team Revocation Serialization

- Branch: `logos/p0-018b1-cf4-team-revocation-serialization`
- Worktree: `/home/navidrezadoost/logos-wt/p0-018b1-cf4`
- Cut from: `d5801b282f` (CF3 authorization-lock recovery)
- Predecessor review: CF3-IR1 (`ee700d55bd`), rejected via `f2-c`
- Owner: Deepseek · Independent Reviewer: GapGPT
- Status: **COMPLETE**
  - Team cleanup now serializes with a Branch merge on the Project row. A
    cleanup that revokes a merge actor's grant can no longer commit inside a
    merge's recheck→persist window.
  - The exact violation the CTO described is reproduced deterministically and
    then closed: recheck passes → cleanup commits the revocation → the merge
    fails closed instead of committing stale authority.
  - The valid ordering the CTO defended (`f2-c`: merge commits, then cleanup
    commits) is preserved and asserted as valid.
  - Full CF2+CF3 regression baseline is unchanged at **107 tests / 704
    assertions / 0 failures**; the eight new CF4 cases pass (**8 / 50 / 0**).

This pass is the follow-up the CF3 report scheduled. CF3 §7 recorded two
residual grant writers that did not take the Project lock; CF4 closes the first
of them (F2 — Team cleanup). The CF3 acceptance report is not edited; this
report is the closure of record for that residual gap.

---

## 1. The CTO correction that governs CF4

CF3-IR1 (`ee700d55bd`) rejected CF3 through a scenario it labelled `f2-c`, in
which a merge commits and a Team cleanup commits shortly after. The CTO
rejected that reading:

- Two `FOR SHARE` locks are compatible, so a merge that holds `FOR SHARE OF p`
  and a cleanup that later runs and commits its revocation is a **valid**
  ordering. The cleanup does not overwrite the merge, and the merge did not
  read authority the revocation had already removed. `f2-c` proves no bug.
- The real violation is the **reverse** ordering:

  > Merge passes the recheck (observes the grant) → Team cleanup **commits** the
  > revocation → Merge commits with stale authority.

CF4 is scoped to that reverse ordering. Stage A reproduces it against the real
merge path; Stage D closes it; Stages E/F prove both directions.

---

## 2. Stage A — the violation, reproduced deterministically

Fixture: a team with an owner and one editor holding a `project-editor`
`project_profile_rel` grant on an Organization Project; a Main file plus two
Branches; a direct merge preview computed.

Procedure (single disposable PostgreSQL, `penpot_cf4_qa1`):

1. A helper connection `H` takes `BEGIN` and holds `FOR UPDATE` on the target
   branch **file** row — the exact row the merge's `persist-file!` step needs.
2. The real `merge-logos-branch` runs on a second connection. It passes the
   initial edit check, takes the file advisory locks, takes `FOR SHARE OF p` and
   passes `recheck-edit-authority-under-lock!` (the grant is still present), then
   parks at `fu/get-file` (the first barrier inside `execute-merge!`, which needs
   `FOR SHARE OF f` on the file row `H` holds).
3. PostgreSQL state captured while the merge is parked:
   - holder backend `idle in transaction`, holds the file-row lock;
   - merge backend `active`, wait event `Lock/transactionid`, `pg_blocking_pids`
     = `{holder}`; current statement is the `SELECT f.id, f.project_id, …` file
     read inside `execute-merge!`;
   - `project_profile_rel` grant row for the editor is present (`1`).
4. The real `delete-team-member` runs to completion and **commits** the
   revocation (deletes the editor's grant).
5. `H` commits (releases the file row). The merge resumes, finishes
   `persist-file!`, writes the ledger row, and **commits with `status "ok"`**
   even though the grant had already been revoked.

Captured evidence (the exact bug):

```
holder pid 125 : idle in transaction   (holds file row)
merge  pid 126 : active, wait Lock/transactionid, blockers {125}
                 query: SELECT f.id, f.project_id, f.created_at ... (execute-merge!)
grant before cleanup : 1
grant after cleanup  : 0      (cleanup committed)
merge result         : :status "ok", content persisted, ledger row written
```

This is precisely "recheck saw the grant → cleanup committed the revocation →
merge committed with stale authority." It is the ordering the CTO named, not
`f2-c`.

A test-layer bug was found and fixed here: `fx/exec-one!` runs through the pool,
so `pg_backend_pid()` reported the pool backend, not the helper connection. The
evidence capture was corrected to use `db/exec-one! holder [...]` for the holder
pid. The bug did not affect the production code.

---

## 3. Stage B — the lock mode

The cleanup must take a Project row lock that **conflicts with every lock the
merge and the grant writer take on that row**, so it serializes with them. The
merge path touches the Project row in two places:

- `recheck-edit-authority-under-lock!` → `FOR SHARE OF p` (the CF3 lock).
- `persist-file!` → `update project set modified-at = …`, which PostgreSQL
  performs as `FOR NO KEY UPDATE` on the Project tuple.

The grant writers (`projects.clj`) take `FOR UPDATE OF p` first.

Full PostgreSQL row-lock compatibility matrix, confirmed with two-session
`psql` probes on the real schema:

| Held ↓ / Requested → | `FOR SHARE` | `FOR NO KEY UPDATE` | `FOR UPDATE` | `FOR KEY SHARE` |
|----------------------|-------------|---------------------|--------------|-----------------|
| `FOR SHARE`          | compat      | **block**           | **block**    | compat          |
| `FOR NO KEY UPDATE`  | **block**   | **block**           | **block**    | compat          |
| `FOR UPDATE`         | **block**   | **block**           | **block**    | **block**       |
| `FOR KEY SHARE`      | compat      | compat              | **block**    | compat          |

Schema-specific probes on the actual `project` / child tables:

1. cleanup `FOR NO KEY UPDATE` vs merge `FOR SHARE` → **blocks** (the fix).
2. merge `FOR SHARE` vs cleanup `FOR NO KEY UPDATE` → **blocks** (the fix).
3. cleanup `FOR NO KEY UPDATE` vs an FK `FOR KEY SHARE` insert that references
   the Project → **compatible** (unrelated creation keeps working).

**Decision: the cleanup takes `FOR NO KEY UPDATE` on each affected Project
row.** It is the narrowest mode that conflicts with the merge's `FOR SHARE`
and with the merge's persist `FOR NO KEY UPDATE` and the grant writer's
`FOR UPDATE`, while staying compatible with `FOR KEY SHARE` so file/child
creation under the Project is not blocked.

---

## 4. Stage C — lock-order and ABBA safety

Every writer on the shared resource is the Project row; there is no second
shared resource that could form a cycle with it.

- **Merge** (`merge-logos-branch-tx`): sorted File advisory locks → `FOR SHARE
  OF p` (recheck) → later `FOR NO KEY UPDATE` on the same Project row
  (`persist-file!`). Same row, same connection, monotonic upgrade
  (`FOR SHARE` → `FOR NO KEY UPDATE` is allowed on a row the transaction
  already holds `FOR SHARE` on). It never takes File advisory locks after the
  Project lock.
- **Cleanup** (`delete-team-rels`): `FOR NO KEY UPDATE` on each affected
  Project row only, then the four deletes. It takes **no** File advisory
  locks, so it cannot be the other side of a File-advisory/Project cycle.
- **Grant writer** (`projects.clj`): `FOR UPDATE OF p` on the Project row,
  then grant-row `FOR UPDATE`. It never takes File advisory locks.

Therefore the only edge between any two of these is the Project row. Because
only one Project row is involved per merge, and a cleanup locks **multiple**
Project rows, ABBA is possible only between two cleanups that lock overlapping
Project sets in different orders. The cleanup locks in a stable
`ORDER BY project.id ASC` sequence (`sql:get-team-project-ids-to-revoke`) and
re-locks in that sorted order, so two cleanups acquire the same rows in the
same order and cannot form a cycle. A merge holds a single Project row, which
cannot be part of an ABBA cycle.

F2-06 asserts this empirically with two overlapping cleanups and a merge on the
same Project running concurrently: none of the three raises `40P01`.

---

## 5. Stage D — the fix (`teams.clj`)

`backend/src/app/rpc/commands/teams.clj`, inside `delete-team-rels`:

```clojure
(def ^:private sql:get-team-project-ids-to-revoke
  "SELECT DISTINCT p.id
     FROM project AS p
     JOIN project_profile_rel AS ppr ON (ppr.project_id = p.id)
    WHERE p.team_id = ? AND ppr.profile_id = ?
    ORDER BY p.id ASC")

(def ^:private sql:lock-team-project-row-for-cleanup
  "SELECT p.id FROM project AS p WHERE p.id = ? FOR NO KEY UPDATE")

(defn- lock-team-project-rows-for-cleanup!
  [conn profile-id team-id]
  (let [ids (db/exec! conn [sql:get-team-project-ids-to-revoke team-id profile-id])]
    (doseq [{id :id} (sort-by :id ids)]
      (db/exec-one! conn [sql:lock-team-project-row-for-cleanup id]))))

(defn- delete-team-rels
  [conn profile-id team-id]
  (lock-team-project-rows-for-cleanup! conn profile-id team-id)
  ;; ... existing four deletes ...
  )
```

Both `leave-team` and `delete-team-member` call `delete-team-rels` inside a
`::db/transaction true` command, so the locks and the deletes commit together.
The lock is held until the cleanup transaction ends. If a merge is already past
its recheck and holds `FOR SHARE OF p`, the cleanup's `FOR NO KEY UPDATE` waits
for the merge to commit or roll back, then deletes the grant. If the cleanup
acquires the lock first, the merge's recheck `FOR SHARE OF p` waits until the
cleanup commits, then the recheck observes the revoked grant and fails closed
with `not-found` (`perms/get-organization-project-permissions` reads
`project_profile_rel` through a plain SELECT, which sees the committed delete
under READ COMMITTED).

No merge code changes were needed; CF3's `FOR SHARE OF p` recheck is the
conflicting party, and `persist-file!`'s `FOR NO KEY UPDATE` is a second,
independent conflicting party.

---

## 6. Stage E — new coverage

`backend/test/backend_tests/rpc_logos_cf4_team_revocation_test.clj`. Each
assertion reads persisted state (file/`file_data` snapshots, `logos_branch_merge`
ledger rows, `project_profile_rel` grant rows) and, where relevant, PostgreSQL
lock state (`pg_blocking_pids`, `pg_stat_activity`), never only the RPC
response. The suite uses the merge fixtures' destructive-reset guard, so it runs
only on a `penpot_..._qaN` database.

| Case | Scenario | Path | Asserts |
|------|----------|------|---------|
| F2-01 | merge first, then cleanup (the CTO's valid `f2-c` ordering) | direct merge | merge commits `ok` with the grant present; content persisted; cleanup then revokes; exactly one ledger row |
| F2-02 | **THE FIX** — cleanup holds `FOR NO KEY UPDATE` + uncommitted revocation; merge arrives | direct merge | merge blocks on the Project lock (`pg_blocking_pids` contains the holder); after the cleanup commits the merge returns **not-found**, persists no content, writes no ledger row |
| F2-03 | same window on the protected Main path | approved Main merge | approved merge blocks on the cleanup lock; after the revocation commits it fails closed; Main unchanged |
| F2-04 | real `delete-team-member` and `leave-team` against a held merge-side `FOR SHARE OF p` | both cleanup RPCs | each blocks while the merge-side `FOR SHARE` is held, completes and revokes only after release |
| F2-05 | Publishing (`FOR SHARE`) compatibility at the lock level | SQL only | a second `FOR SHARE` does not block (Publishing compatible with the merge) |
| F2-06 | two overlapping cleanups + a merge, same Project | concurrent | no `40P01` on any operation; both cleanups complete; grant revoked |
| F2-07 | ledger/revn consistency | direct merge | denied merge → no ledger row, revn unchanged; applied merge → exactly one ledger row, revn +1 |
| F2-08 | negative controls | direct merge + concurrent | no-grant merge denied not-found; a cleanup on team A does **not** block or affect a merge on an unrelated team B, and team B's grant is untouched |

Result on a fresh `penpot_cf4_qa2`: **8 tests, 50 assertions, 0 failures.**
Every deadlock check runs inside `t/is` with bounded times, so a `40P01` would
surface as an assertion failure rather than a hang.

Two earlier local failures were test-authoring defects, not production issues,
and are fixed: an `ex-data` assertion was reading the wrapped `ExceptionInfo`
as a map, and a `create-org-project-on-team!` call was missing its `org`
argument.

---

## 7. Stage F — F3 disposition (Organization status writers)

CF3 §7 also recorded F3: transitions that set `logos_organization.status` away
from `active` are not serialized by the Project row lock. The CF4 mandate asks
for a disposition of F3.

Audit of `logos-branch-reviews` (`backend/src/app/rpc/commands/logos_branch_reviews.clj`):

- The commands that write review **status** are `create`, `assign-reviewer`,
  `request-changes`, `resubmit`, `approve`, `cancel`, `merge-approved`. Every
  one of them locks the **review row** (`sql:lock-review` = `FOR UPDATE`) and
  none of them writes `project_profile_rel` or changes a grant.
- Grant-producing authority is written only by `projects.clj`'s grant writers,
  which take `FOR UPDATE OF p` (serialized by the cleanup's `FOR NO KEY UPDATE`
  and by the merge's `FOR SHARE`).
- The permission resolver reads `logos_organization.status` and
  `project_profile_rel` through plain SELECTs; the same resolver is used by
  both merge consumers, and both consumers take `FOR SHARE OF p` before the
  recheck (CF3) and therefore before the resolver runs against a cleaned-up
  grant.

**Disposition: no status-writer RPC exists that grants merge authority outside
the locked paths.** There is no status-writer code to serialize in this
checkout, so F3 needs no code change in CF4. If a future status writer grants
Project authority, it must go through the `projects.clj` grant writers (which
already conflict with the cleanup lock) or take the Project row lock itself;
that is a forward-compatibility contract, not an open defect here. F3 is
recorded as **“not applicable in this checkout; contract recorded”** rather than
closed or deferred.

---

## 8. Stage G — regression evidence

Each suite was run on a fresh disposable database on the isolated PostgreSQL
(`127.0.0.1:25445`) and Valkey (`127.0.0.1:26392`). The HTTP suite boots its own
in-process backend and ran against `penpot_cf4_http_qa1` with its own env
(`PENPOT_P013C_HTTP_*`); its `isolated-runtime-identity` test confirms the
connection.

| Suite | Result |
|-------|--------|
| `rpc-logos-component-merge-test`         | 47 / 277 / 0 |
| `rpc-logos-native-library-merge-test`    | 11 / 74 / 0  |
| `rpc-logos-qa1-regression-test`          | 12 / 83 / 0  |
| `rpc-logos-qa2-conflict-test`            |  3 / 34 / 0  |
| `rpc-logos-qa3-adversarial-test`         | 11 / 64 / 0  |
| `rpc-logos-cf2-recovery-test`            | 11 / 64 / 0  |
| `rpc-logos-cf3-lock-recovery-test`       |  6 / 29 / 0  |
| `rpc-logos-main-merge-http-test`         |  6 / 79 / 0  |
| **CF2 + CF3 baseline total**             | **107 / 704 / 0** ✔ |
| `rpc-logos-cf4-team-revocation-test` (new) | 8 / 50 / 0 (new) |

Related suites that touch the changed code (run on their own fresh databases):

| Suite | Result |
|-------|--------|
| `rpc-team-test`                | 61 / 385 / 0 |
| `rpc-logos-branch-reviews-test`| 19 / 143 / 0 |
| `rpc-logos-main-protection-test`| 15 / 47 / 0 |

`rpc-project-test` has one pre-existing failure (`test-deletion`, `get-project-files`
after soft-deletion) that fails identically on the base commit without this
change; it is not affected by CF4 and is cited, not counted.

### A test-isolation artifact, diagnosed

Running `rpc-team-test` in the **same** database as other suites produced a
foreign-key error (`logos_organization` still referenced by `project`) that
aborts the run. This is a database-state artifact: `rpc-team-test` does not
truncate `project`/`logos_organization` between its own runs, so leftover rows
from other suites collide. Run alone on a fresh database, `rpc-team-test` is
**61 / 385 / 0**. The methodology used here (one fresh database per suite or
compatible group) matches the CF3 report and avoids the artifact; it is not a
CF4 regression.

### Formatting and lint

- `cljfmt check` on `teams.clj` and the new test file: **clean**.
- `clj-kondo --lint` on both files: **0 errors, 0 warnings**.
- `git diff --check`: **clean**, including the new test file.

---

## 9. Acceptance against the CTO directive

| Criterion | Result |
|-----------|--------|
| Reproduce the reverse-ordering violation (recheck → cleanup commits → merge commits) | ✔ Stage A, captured with real RPCs and lock state |
| Reproduce it deterministically | ✔ helper holds the file row; merge parked at `execute-merge!`; two stable backends |
| Design a genuinely conflicting lock | ✔ `FOR NO KEY UPDATE` conflicts with the merge's `FOR SHARE` and `FOR NO KEY UPDATE` and the grant writer's `FOR UPDATE`; matrix verified |
| Lock-order / ABBA safety | ✔ only the Project row is shared; cleanup locks are single-resource and sorted; F2-06 shows no `40P01` |
| Implement the fix in the team cleanup | ✔ `delete-team-rels` takes the lock before the deletes |
| Preserve the valid `f2-c` ordering | ✔ F2-01 asserts it as valid |
| Fail closed for the fix | ✔ F2-02 (direct merge) and F2-03 (approved Main) return not-found, no content, no ledger row |
| F2-01..F2-08 regressions | ✔ 8 / 50 / 0 |
| F3 disposition | ✔ no status-writer RPC grants authority; contract recorded |
| Baseline 107 / 704 / 0 + new tests + fmt/lint/diff-check/check-commit | ✔ |
| No SF2-F1 production change, no permission-framework redesign | ✔ |

---

## 10. Change inventory

Production:

- `backend/src/app/rpc/commands/teams.clj`
  - `sql:get-team-project-ids-to-revoke`, `sql:lock-team-project-row-for-cleanup`,
    `lock-team-project-rows-for-cleanup!` (new).
  - `delete-team-rels` takes the Project locks before the deletes.

Tests:

- `backend/test/backend_tests/rpc_logos_cf4_team_revocation_test.clj` (new).

Docs:

- this report.

Not touched (by directive): SF2-F1 production, the permission-framework
redesign, GapGPT evidence branches, P0-019B, P0-020B, the primary checkout,
migrations or feature flags. No push, merge, deploy, migrate or flag change was
performed from this worktree.

---

## 11. For independent review (GapGPT)

Points the reviewer should confirm:

1. **Stage A** reproduces the exact CTO ordering, not `f2-c`.
2. **Lock mode:** `FOR NO KEY UPDATE` is the smallest mode that serializes the
   cleanup with both the merge's `FOR SHARE` recheck and its `FOR NO KEY UPDATE`
   persist, and with the grant writer's `FOR UPDATE`, while staying compatible
   with the FK `FOR KEY SHARE`.
3. **ABBA:** the cleanup never takes File advisory locks, so it cannot form a
   cycle with the merge; multi-project cleanups lock in sorted id order.
4. **F2-02 / F2-03** are the fix proof; **F2-01** preserves the valid ordering.
5. **F3** is dispositioned correctly: no status-writer RPC grants authority in
   this checkout.
