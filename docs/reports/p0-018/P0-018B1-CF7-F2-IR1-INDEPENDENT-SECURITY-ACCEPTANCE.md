# P0-018B1-CF7-F2-IR1 Independent Security Acceptance

Reviewed production candidate: `99baf1144179f92d4bd4e95c3bfec6985bb297e4`
Candidate parent: `74759df305818e2876cfefe9c69f17a515ab23d1`
Production implementation: `2c13c74ed4177dd0e451f11bbed6f3898596f1d8`
F1 baseline: `1ac1a3f91b7e46acb89de07d505c9547ec7898a0`
Historical negative-control reference: `c347ef038eb96885868a83641b2a9d40399099f3`

## Verdict

| Review axis | Verdict |
|---|---|
| File lifecycle authorization (`rename-file`, `delete-file`, `create-file`) | ACCEPT |
| Content authorization (`update-file`, `create-logos-branch`) | ACCEPT |
| Permission semantics and alternate grants | CONDITIONAL |
| Lock ordering and concurrency | REJECT |
| Regression compatibility | CONDITIONAL |
| Overall CF7-F2 implementation | REJECT |

The five RPCs recheck edit permission after acquiring a conflicting Project
lock, and the focused authorization suites pass. However, a real
`update-file` and `move-files` pair produces a PostgreSQL deadlock (`40P01`).
The integration gate therefore remains closed under the assigned verdict
rules. The deadlock risk was already called out as conditional in the CF7-F1
independent review; this review confirms it with an actual RPC schedule.

## Source and transaction review

The exact diff from `2c13c74ed4` to `99baf11441` adds content authorization
tests and reports only. It makes no production-source changes. The production
commit changes these five RPCs:

| RPC | Transaction and protected order |
|---|---|
| `rename-file` | Transaction wrapper; Project `FOR SHARE`; permission recheck; rename persistence. |
| `delete-file` | Explicit `db/tx-run!`; Project `FOR SHARE`; permission recheck; deletion persistence. |
| `create-file` | Transaction wrapper; existing Team `FOR UPDATE`; Project `FOR SHARE`; permission recheck; File and grant inserts. |
| `update-file` | Transaction wrapper; File advisory lock; Project `FOR SHARE`; permission recheck; File read and persistence. |
| `create-logos-branch` | Transaction wrapper; source File advisory lock; Project `FOR SHARE`; permission recheck; snapshot, working File, and branch inserts. |

The locks are transaction-scoped and remain held through commit or rollback.
Team role and membership writers lock affected Project rows with
`FOR NO KEY UPDATE`; Organization Project grant writers use `FOR UPDATE` on
the Project. Both modes conflict with the protected `FOR SHARE` lock. The
Team Project lock set is ordered by Project id. Organization Projects are
included by the File-to-Project lookup and by the Project lock query.

The check occurs after the Project lock is granted, so a revocation committed
while the RPC waits is visible to the check; a revocation that starts after
the check waits for the File mutation transaction. The create-file Team-then-
Project order agrees with the Team writer order. The two content RPCs take the
File advisory lock before the Project lock, matching Merge's initial order.

Source review does not establish alternate-grant preservation for every RPC,
Organization grant revocation races for all five RPCs, approved Main Merge
compatibility, Publishing end-to-end behavior, or concurrent authorized
mutation outcomes. The existing focused tests exercise Team-role revocation
and normal owner operations, but do not cover all those cases.

## Independent runtime evidence

Runtime used a newly created, isolated PostgreSQL 15.20 database
`penpot_cf7f2_qa1` and Valkey 8.0 on local-only ports. Assertions were enabled.
No shared or Live database was used.

| Suite | Result |
|---|---|
| CF7-F2 lifecycle authorization | 9 tests, 27 assertions, 0 failures |
| CF7-F2 content authorization | 4 tests, 14 assertions, 0 failures |
| Independent `update-file` / `move-files` lock-graph probe | 1 test, 5 assertions, 0 failures; PostgreSQL deadlock observed |
| Branches | 55 tests, 359 assertions, 0 failures |
| Approved Main protection | 15 tests, 47 assertions, 0 failures |

The F2 authorization tests check denial and persistence after the role change,
including unchanged File names, deletion state, revision, and branch count.
They also check normal successful calls. Their race gates use a fixed 400 ms
pause rather than verifying the blocked backend with PostgreSQL activity
views, so the schedule is timing-based.

### Confirmed Project lock-upgrade deadlock

The independent test
`backend/test/backend_tests/rpc_logos_cf7f2_lock_graph_test.clj` uses actual
`update-file` and `move-files` RPC calls. A third transaction initially holds
Project `FOR SHARE`, which pauses `update-file` at its later Project timestamp
update. `move-files` then acquires compatible Project `FOR SHARE` locks and
waits to update the same File row. Releasing the third transaction leaves
this cycle:

```text
move-files: UPDATE file SET project_id waits for update-file's File row lock
update-file: UPDATE project SET modified_at waits for move-files' Project share lock
```

The PostgreSQL 15 server log records `ERROR: deadlock detected`, with those
two statements in the wait graph and the File tuple update as the context.
PostgreSQL reports this deadlock as SQLSTATE `40P01`; the independent test
also confirms the database deadlock counter increased. This is a confirmed,
reachable application-level deadlock, not a hypothetical schedule.

The existing F1 review identified the same Project timestamp lock-upgrade
concern as unresolved. This run confirms it; it does not show that F2
introduced the problem. The F2 code keeps the Project share lock until the
content mutation transaction ends, so the combined candidate still has the
cycle.

### Regression limitation

A combined multi-namespace regression invocation ran through several hundred
assertions, then stopped in test fixture setup with a PostgreSQL foreign-key
error deleting a `logos_organization` row still referenced by `project`.
Because that invocation did not finish, no aggregate regression result is
claimed for File, Project, Team, Organization Project permission, or
management suites. The candidate's author-reported `rpc-project-test` failure
was not independently reclassified here. Branches and Approved Main
protection were run separately and passed as listed above.

The historical six-RPC vulnerable-baseline controls were not rerun in this
review. Their results in the implementation reports remain author-reported,
not independent evidence for this disposition.

## Final disposition

The five authorization corrections pass their focused candidate tests and
the source-level serialization review. Permission edge cases and part of the
requested regression matrix remain unverified. Most significantly, the
actual `update-file` / `move-files` deadlock is confirmed. Under the assigned
rule that a reachable application-level deadlock is REJECT, CF7-F2 is
**REJECTED for integration**. No production code was changed. No push,
Main merge, deployment, Live activation, or Unified Integration occurred.
