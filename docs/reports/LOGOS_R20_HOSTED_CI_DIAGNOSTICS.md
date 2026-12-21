# LOGOS R20 — Hosted CI Diagnostics

**Date:** 2026-12-21
**Issue context:** #150
**Branch:** `development`
**Starting local SHA:** `4f0664bb4faeeb0e7ee77f916c6cac2f7e1ff95e`
**Affected run:** `50660409261`, attempt `2`, job `156325356439`
**Status:** **COMPLETE — diagnostics added; hosted rerun pending**

## Previous failure

The hosted Backend job advanced beyond the earlier Maven 429 failure, passed the
PostgreSQL and Valkey readiness checks, passed formatting and linting, and began
Backend test execution. It then terminated with:

```text
java.net.ConnectException: Connection refused
```

The Clojure crash report was written to
`/tmp/clojure-5651181871293876725.edn` inside the completed container. It was not
retained as a usable artifact. The failing namespace, phase and destination were
therefore not proven in R19.

## Diagnostics added

`.github/workflows/tests-backend.yml` now:

- assigns an id to the Backend test step and records its original outcome;
- writes a bounded summary to `/tmp/penpot-ci-diagnostics/summary.txt` on failure;
- records the CI phase and PostgreSQL/Valkey readiness states;
- records the original Clojure report filename when present;
- extracts the exception class, message, cause chain and reported phase;
- records relevant application and JVM call-site identifiers;
- extracts safe host/port candidates without treating them as the cause;
- uploads only the structured summary as a run/attempt-specific artifact;
- retains the artifact for three days;
- keeps artifact upload non-blocking with `continue-on-error: true`.

The raw EDN report is never uploaded.

## Sanitization and failure behavior

The summary redacts URI-shaped values and secret-like key/value pairs before
writing or uploading. It does not print passwords, tokens, cookies,
authorization headers, private keys or complete connection URLs. The endpoint
extractor reports only host/port candidates found in the crash text and does not
select a failing service.

The diagnostics step runs only after a failed step. The upload step is gated on
the Backend test step having a `failure` outcome and cannot change that outcome.
Upload failure is non-blocking. A missing or malformed Clojure report produces an
explicit `unavailable` field while preserving the original test failure.

## Validation

- Synthetic summary validation: PASS, exit 0.
  - `ConnectException` input handled.
  - Nested cause and phase values retained.
  - Missing report handled as `unavailable`.
  - Secret-like URI content redacted.
  - Original failed outcome retained in the summary.
- Workflow YAML parse: PASS, exit 0.
- `git diff --check`: PASS, exit 0.
- No production or authorization code changed.
- R16 database and Valkey guards were not changed.
- Focused Backend integration tests were not rerun because this change only
  affects the workflow diagnostics path and hosted services are unavailable
  locally.

## Remaining limitations

The previous GitHub run remains without a usable crash artifact, so its exact
connection destination is still unknown. The new behavior requires a fresh
hosted run after publication to prove the artifact contents and phase reporting.
The diagnostics provide evidence; they do not repair a failed test or identify a
root cause without a new crash report.

## Publication and verification

The human operator must fetch `origin/development`, verify that it is an
ancestor of the local commit, and push `development` normally. After publication,
inspect the Backend workflow run for the published SHA. If it fails, download the
three-day diagnostics artifact and classify the first authoritative failure
before changing configuration or code.

Team-derived runtime remains disabled. R15 Main Merge authorization is unchanged.
Nitrate licensing remains unresolved. Issue #150 remains `PARTIAL / NO-GO`.
Issue #151 was not started.
