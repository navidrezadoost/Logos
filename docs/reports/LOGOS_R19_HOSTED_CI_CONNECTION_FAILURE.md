# LOGOS R19 — Hosted Backend CI Connection Failure

**Date:** 2026-12-20
**Issue context:** #150
**Branch:** `development`
**Published baseline:** `64eb19c285cd40a006f083bfcac254b4da44e95c`
**GitHub run:** `50660409261`
**Attempt:** `2`
**Job:** `156325356439`
**Status:** **BLOCKED — required hosted evidence unavailable**

## Local state

- Local branch: `development`
- Local HEAD: `64eb19c285cd40a006f083bfcac254b4da44e95c`
- Working tree: clean before this report
- Fresh remote fetch: failed with `Recv failure: Connection reset by peer`
- Cached `origin/development`: `64eb19c285cd40a006f083bfcac254b4da44e95c`
- The cached remote reference is not treated as fresh synchronization evidence.

## Hosted failure evidence

The supplied hosted summary reports:

```text
Execution error (ConnectException)
at sun.nio.ch.Net/pollConnect
Connection refused (connect failed)
```

It also names the in-container Clojure report:

```text
/tmp/clojure-5651181871293876725.edn
```

The complete job log and that in-container EDN report were not available to this
agent. GitHub API access for the run and job was reset by the network, and no
persisted copy was found in the checkout or local temporary files.

The active test namespace, initialization phase, exception cause chain, and
connection destination are therefore **unproven**. No destination host, port,
service, proxy, or test is inferred from the generic `ConnectException`.

## Repository inspection

The committed workflow already has explicit PostgreSQL and Valkey services and
readiness checks in `.github/workflows/tests-backend.yml`:

- PostgreSQL readiness uses `pg_isready` against `postgres`.
- Valkey readiness uses `redis-cli -h redis ping`.
- Backend tests use the same explicit PostgreSQL URI and Valkey URI.
- Failure diagnostics record the CI phase, service probe states, approved
  endpoint identity, Clojure exception class, and relevant call-site identifiers.

The backend runner refuses to start without an explicitly authorized disposable
PostgreSQL URI and `PENPOT_TEST_DATABASE_DISPOSABLE=true`.

No local evidence identifies whether the hosted refusal came from PostgreSQL,
Valkey, the HTTP test runtime, an auxiliary service, a network-dependent test,
or a proxy configuration.

## Correction decision

No implementation or workflow correction was made. Changing service startup,
fixture ordering, endpoint configuration, or test behavior without the complete
Clojure exception report would be speculative.

The existing R15 Main Merge authorization, R16 disposable database guard, Valkey
configuration validation, negative authorization tests, and standalone behavior
remain unchanged.

## Validation

No focused integration test was run for this incident because the failing hosted
component and destination are unknown. No test assertion was removed or bypassed.
No production code, authorization policy, workflow configuration, or test safety
control was changed.

## Remaining action

Obtain the complete log for GitHub Actions run `50660409261`, attempt `2`, job
`156325356439`, including the Clojure EDN report if GitHub retained it. Then
identify the first authoritative stack frame and destination before selecting a
correction.

Fresh hosted publication is required to validate any later correction.

Team-derived runtime remains disabled. Nitrate licensing remains unresolved.
Issue #150 remains `PARTIAL / NO-GO`. Issue #151 was not started.
