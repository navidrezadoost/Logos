# LOGOS R26 — Clone Template PgArray Fix

**Issue:** #150
**Starting local SHA:** 8354feb0584b9717f0c9699642b38bdc37f682a1
**Fresh remote development SHA:** 461899d2f9d04ce4746e306616fa7d59ae5f50f6
**Branch:** development
**Working tree before change:** clean

## Root cause

R25 established that `clone-template` passed a raw PostgreSQL JDBC
`PgArray` from the Team row into
`app.common.features/get-team-enabled-features`. That function expects a
Clojure collection and failed with:

```text
IllegalArgumentException: Don't know how to create ISeq from:
org.postgresql.jdbc.PgArray
```

The failing path was
`backend/src/app/rpc/commands/management.clj:598-609`.

The repository already defines the canonical Team decoder at
`backend/src/app/rpc/commands/teams.clj:100-105`. It uses
`db/decode-pgarray` for non-null feature arrays and preserves null and
empty collection semantics.

## Implementation

The only production change decodes the Team row before feature resolution:

```clojure
team (-> (db/get-by-id pool :team (:team-id project))
         (teams/decode-row))
```

No authorization, feature flag, subscription, import security, audit, RPC
schema, Main Merge, or CI workflow code changed.

## Regression coverage

The existing authorized clone tests were retained and now exercise the
corrected PostgreSQL-backed path:

- `clone-template`
- `clone-template-audit-events-carry-team-id`

A focused negative regression test was added:

- `clone-template-rejects-unauthorized-profile`

It confirms that a profile without project access still receives
`:not-found`.

## Validation

All runs used disposable PostgreSQL 17 and isolated Valkey 9 services with
explicit disposable-test authorization.

```text
clojure -M:dev:test --focus :backend-tests.rpc-management-test
  --no-randomize --reporter kaocha.report/documentation
```

Result: **16 tests, 125 assertions, 0 failures, 0 errors; exit 0**.

```text
clojure -M:dev:test --focus :backend-tests.rpc-binfile-test
  --no-randomize --reporter kaocha.report/documentation
```

Result: **8 tests, 33 assertions, 0 failures, 0 errors; exit 0**.

Quality checks in `penpotapp/devenv:latest`:

- `cljfmt check --parallel=true src/ test/`: exit 0.
- `clj-kondo --parallel --lint ../common/src/ src/`: exit 0,
  zero warnings and zero errors.
- `git diff --check`: exit 0.

The management namespace improved from the R25 baseline of 15 tests, 124
assertions, and three failures to a clean run. The new negative test proves
that the authorization boundary remains enforced.

## Remaining R25 groups

These remain open and were not changed by R26:

- RPC Project soft-delete/read contract.
- CF6 deadlock probe synchronization.
- P0011B isolated-test topology.
- RPC Documentation Malli schema reference.

## Safety status

- R15 Main Merge authorization unchanged.
- R16 disposable database and Valkey guards unchanged.
- R24 dual-job P014A topology unchanged.
- Team-derived runtime remains disabled.
- Nitrate licensing remains unresolved.
- No push or production activation occurred.
- Issue #150 remains **PARTIAL / NO-GO**.
- Issue #151 was not started.

**Validation status:** COMPLETE pending local commit publication.
