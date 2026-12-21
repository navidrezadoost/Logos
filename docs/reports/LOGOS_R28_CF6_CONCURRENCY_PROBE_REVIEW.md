# LOGOS R28 — CF6 Concurrency Probe Review

**Issue:** #150
**Branch:** `development`
**Starting local SHA:** `55a3f209c18240c15ab145f0c138588ca4150a05`
**Last verified remote SHA:** `461899d2f9d04ce4746e306616fa7d59ae5f50f6`
**Status:** COMPLETE locally; hosted rerun required

## Approved contract

The CTO approved contract B: prevent the historical ABBA deadlock while
preserving transaction serialization, lock ordering and authorization
safety. The former mandatory `40P01` assertion is obsolete for the current
`leave-team` execution path.

## Implementation

The only source change is the test harness in
`backend/test/backend_tests/rpc_logos_cf6_deadlock_probe_test.clj`.
Production code was not changed.

The test now coordinates a real Publishing stand-in and the real
`leave-team` RPC as follows:

1. Publishing begins a transaction and acquires Project `FOR SHARE`.
2. `leave-team` attempts Project `FOR NO KEY UPDATE` and is observed as
   blocked by the Publishing backend.
3. The harness records blocked PID, blocker PID, waiting lock mode and the
   active Project lock query from `pg_stat_activity` and `pg_locks`.
4. Publishing reads the owner's membership row with `FOR SHARE` and must
   complete with `:granted`.
5. Publishing commits and releases Project.
6. `leave-team` must complete without timeout or exception.
7. The final state must remove the departing owner and leave the reassigned
   heir as Team owner.

The test uses bounded polling and explicit transaction completion. It does
not use an arbitrary sleep to create an interleaving, and it fails on
unexpected exceptions, timeout, authorization result or inconsistent state.

## Validation

All runs used disposable PostgreSQL 17 and isolated Valkey 9 with the R16
disposable-database guards enabled.

Focused CF6 command:

```text
clojure -M:dev:test --focus :backend-tests.rpc-logos-cf6-deadlock-probe-test
  --no-randomize --reporter kaocha.report/documentation
```

Result for each of three repetitions: **1 test, 9 assertions, 0 failures,
0 errors, exit 0**.

The captured lock evidence identified a blocked backend and blocker backend,
reported waiting mode `ShareLock`, and showed the active query contained the
Project lock statement. Publishing completed, then `leave-team` completed
and the owner-transfer state was correct in every repetition.

CF7 control command:

```text
clojure -M:dev:test --focus :backend-tests.rpc-logos-cf7f3-lock-order-test
  --no-randomize --reporter kaocha.report/documentation
```

Result: **2 tests, 2 assertions, 0 failures, exit 0**. The existing CF7
control remains unchanged and PostgreSQL recorded real `40P01` deadlocks
for its deliberately old Project/File lock order.

Relevant authorization and serialization suites:

- `rpc-team-test`: **61 tests, 385 assertions, 0 failures, exit 0**.
- `rpc-logos-cf6-unified-authorization-test`: **12 tests, 72 assertions,
  0 failures, exit 0**.

Quality checks:

- `cljfmt check --parallel=true src/ test/`: required before commit.
- `clj-kondo --parallel --lint ../common/src/ src/`: required before
  commit.
- `git diff --check`: required before commit.

## Contract assessment

The former CF6 test expected `40P01` after observing only that
`leave-team` was blocked by the Project lock. That observation did not prove
that `leave-team` owned the membership row, so it did not prove an ABBA
cycle. Under the current implementation, Project locking happens before
membership mutation. Publishing can therefore finish its membership read,
release Project, and let `leave-team` continue safely.

The revised test proves this current serialization contract and retains the
CF7 historical deadlock control. No production lock order, permission
predicate, timeout, migration or CI workflow was changed.

## Delivery and remaining requirements

The R28 report is updated together with the authorized test-harness change.
A commit is allowed only after the formatting, lint and diff checks pass and
`./scripts/check-commit --commit HEAD` succeeds. No push is authorized.

A hosted Backend rerun is still required. Team-derived runtime remains
disabled, Nitrate licensing remains unresolved, Issue #150 remains
**PARTIAL / NO-GO**, and Issue #151 was not started.
