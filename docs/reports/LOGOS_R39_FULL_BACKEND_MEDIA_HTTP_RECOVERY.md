# LOGOS R39 — Full Backend Media and HTTP Recovery

**Date:** 2026-12-21
**Branch:** `development`
**Starting HEAD:** `70b8587d5f8b95e70292b431efaae931b5c9457e`

## Result

**PARTIAL — the shared suite is green locally after a test-fixture correction, but
the PostgreSQL 18 isolated jobs were not rerun in this environment.** No push,
deployment, production activation, or Issue #151 work occurred.

## Evidence and causes

R38C reported 26 failures: 22 in `rpc_media_test` and four in
`rpc_binfile_export_http_test`.

- The 22 media failures were caused by the two tests downloading
  `https://raw.githubusercontent.com/uxbox/uxbox/develop/sample_media/images/unsplash/anna-pelzer.jpg`.
  The runtime raised `java.net.ConnectException: Connection refused` in
  `app.media/download-image` before the RPC completed. Shell proxy variables did
  not configure the Java `HttpClient` used by `app.http.client`.
- The four export failures reproduced locally only when `PENPOT_ADMINS` was
  absent. The HTTP route correctly returned `401 :only-admins-allowed`. With the
  workflow's `PENPOT_ADMINS=p017a-admin@example.test`, the export suite passed.

The historical baseline contains the same external media URL, so this is an
environment-dependent test input rather than a production media regression.

## Correction made locally

The two media tests now mock the existing download seam and read a checked-in
deterministic 9466-byte, 1024x683 JPEG fixture generated locally:

- `backend/test/backend_tests/rpc_media_test.clj`
- `backend/test/backend_tests/test_files/anna-pelzer.jpg`

The production download path, SSRF checks, media validation, storage behavior,
and authorization code were not changed.

## Validation

- Focused media namespace: **42 tests, 244 assertions, 0 failures**; exit 0.
- Focused export HTTP namespace with `PENPOT_ADMINS` and disposable services:
  **7 tests, 32 assertions, 0 failures**; exit 0.
- Full shared suite, excluding the two dedicated isolated namespaces:
  **1972 tests, 10528 assertions, 0 failures**; exit 0.
- `git diff --check`: passed.
- `cljfmt` was corrected for namespace ordering; the project wrapper is not
  available on the host, so formatting was checked inside the project test
  container.
- R38C previously recorded green dedicated results: P014A **46 tests / 598
  assertions** and P0011B **4 tests / 81 assertions**. They were not rerun in
  R39 because the local PostgreSQL 18 disposable container could not start on
  the host network while PostgreSQL 17 already occupied port 5432.

## Remaining limits

Fresh `git fetch origin development` remained blocked by a connection reset, so
remote freshness is unverified. The working tree also contains the earlier
R38 HTTP test edit and staged reports; they were not changed by R39. Because the
dedicated PostgreSQL 18 jobs were not independently rerun, no R39 commit was
created.

Team-derived runtime remains disabled. R15 Main Merge authorization, R16
isolation guards, R24/R30 topology, and the approved product contract remain
unchanged. Nitrate licensing remains unresolved. Issue #150 remains
**PARTIAL / NO-GO**; Issue #151 was not started.
