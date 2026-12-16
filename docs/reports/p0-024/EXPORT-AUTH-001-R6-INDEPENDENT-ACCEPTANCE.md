# EXPORT-AUTH-001-R6 Implementation Validation

Status: implementation validation complete; D1, D2 and D3 of the R4 report
closed in the implementation. This is the implementer's own validation run,
not an independent review.
Tested commit: `1031dc74` (`deepseek_develop`). Unpushed; branch head after
the merge `10dc4d12` of `origin/development` (`c9187f2b`, PR #126) into
`deepseek_develop`. No GapGPT-owned file was changed.

R4 report: `EXPORT-AUTH-001-R4-INDEPENDENT-ACCEPTANCE.md`, tested commit
`46e2e463`.

## Implementation Validation Result

The R4 report raised four items. R6 re-runs the same checks against the
current branch head. Three items are closed in the implementation:

1. **D1 - the exporter suite passes.** `Ran 35 tests containing 119
   assertions. 0 failures, 0 errors.` exit 0. No unhandled rejection. Both
   former TTL tests now check the resolver, and the resolver no longer caches
   (see D3), so the tests assert re-checks on every request.
2. **D2 - the WASM renderer fetches the page.** `is-wasm true` sync export
   returns 200 PNG, an `is-wasm true` job is created and ends, and the proxy
   header trace shows `xclient: penpot-exporter/develop` on `get-page` and
   `get-font-variants`.
3. **D3 - the 60 s cache window is gone.** `c9187f2b` replaced the cache with
   a backend check on every request. A revoked or idle-expired session is
   rejected on the next exporter call, without waiting for a TTL.

**D4 (PR #125 message)** is a maintainer record item and was outside this
re-run.

## Environment (Deepseek-owned, isolated)

Same runtime as R4; processes were not restarted for R6.

| Component | Details |
| --- | --- |
| JDK / Node / Clojure | OpenJDK 27 `/usr/lib/jvm/java-27-openjdk`, Node v24.13.1, Clojure CLI with `JAVA_HOME` |
| emcc | not installed; WASM artifacts cannot be rebuilt here |
| PostgreSQL | 18.7, own data dir, port 5654, DB `penpot_r4` |
| Valkey | 9.1.2, port 6504 |
| Backend | 127.0.0.1:3560, flags include `enable-client-header-check-middleware` and `enable-sec-fetch-metadata-middleware` |
| Exporter | 127.0.0.1:3561, `node target/app.js`, `enable-feature-render-wasm`, bundle built 15:32 from `1031dc74` tree |
| Proxy | 127.0.0.1:3575, same topology as the devenv nginx; header trace on |
| Accounts | `r4-alpha@example.test` and `r4-beta@example.test`, synthetic, in the run DB only; fresh sessions issued for R6 |

Evidence: `~/.local/state/deepseek-export-auth-r4/{logs,evidence}`, run
scripts in `~/.local/state/deepseek-export-auth-r4/run`. R6 files carry the
`-head` suffix or the `r6-` prefix.

## Builds and artifact provenance

| Command | Result |
| --- | --- |
| `rm -rf exporter/target/tests && cd exporter && clojure -M:dev:shadow-cljs compile test` | exit 0, 360 files, 6 compiled, 0 warnings (`/tmp/r6-build-final3.log`) |
| `cd exporter && PENPOT_SECRET_KEY=test-secret-key node target/tests/test.js` | exit 0 (`/tmp/r6-suite-final3.log`, see below) |
| `cd exporter && clojure -M:dev:shadow-cljs release main` | exit 0, 349 files, 8 compiled, 0 warnings, 13.36 s; `target/app.js` 11,541,503 B, built 15:32 (`logs/r6-build-main.log`) |

- `exporter/src/app/auth.cljs` and `exporter/src/app/wasm/render.cljs` were
  last changed before the bundle build; the bundle serves `1031dc74`.
- WASM artifacts: unchanged since R4, sha256
  `3abdba6cdceb1bc0e3223c1a2524f16e3edea648b72e1ed92626bb39913831d9`. No
  emcc, so no fresh WASM build; the R4 hash match still holds.

## Exporter suite

```
Ran 35 tests containing 119 assertions.
0 failures, 0 errors.
```

Per namespace: export-artifact 5/27, auth 6/12, handlers 7/39, export-shapes
1/2, http 1/1, jobs 6/17, renderer-svg 2/4, scheduler 2/5, shell 3/5,
wasm-pool 2/7. Sum equals the run total.

What changed since R4:

- `a294affd`: `p/mcat` argument order in `auth_test.cljs` and
  `renderer_svg_test.cljs` fixed; a helper `h/finish!` calls `(done)` and
  returns nil, so a test body no longer returns the next test's promise.
- `9602afd5` and `1031dc74`: the test runner reports a rejecting async body
  as a `cljs.test` `:error` and calls `done` once, so the run still prints
  its summary and exits 1. A rejection after `done` makes the run exit 1
  too. Verified with two temporary probes, since removed: a body that
  rejects before `done` gave `Ran 7 tests containing 18 assertions. 0
  failures, 1 errors.` exit 1; a body that rejects after `done` gave exit 1.
  Limit: a body that calls `done` and then rejects on a later timer can land
  after the runner's exit timer and is not counted. No product code is
  involved.
- `c9187f2b`: the TTL tests were replaced by
  `unresolved-session-is-checked-again-on-the-next-request` and
  `revoked-session-is-rejected-on-the-next-request`, which assert that each
  call asks the backend again.

### CR-E03 - async mock lifetime

The two expired-session job tests in `handlers_test.cljs` used `with-redefs`
around handlers that start their work asynchronously. `with-redefs` restores
the original vars when its body returns, before the continuations run, so
the `effects` atom could not see a job operation. The tests now use
`h/pinned` (`exporter/test/exporter_tests/helpers.cljs`), which keeps the
mocks installed until the handler promises settle. The new test
`job-mocks-record-operations-that-run-after-the-check` pins the same mocks
with a valid session and asserts the recorded operations
(`{:create 1 :cancel 1 :fetch 3}` and `{:create 1 :lookup 1 :cancel 1 :fetch 3}`),
so the `empty?` assertions fail when an unexpected job operation runs.

### CR-E04 - negative controls

`exporter-tests.negative-control-test` holds five tests for rejection,
continuation, duplicate completion, and late rejection. The runner keeps this
namespace out of the default run and accepts it only through `--focus`.
`node scripts/test-negative-controls.js` (`pnpm run test:negative-controls`)
runs it and checks that the process exits 1, reports the rejection as a test
error, continues after the rejection, advances once after duplicate `done`
calls, and records the post-`done` rejection. Result: all 10 checks pass
(`/tmp/cr-final/neg.log`).

## Runtime validation

All requests through the proxy (`http://127.0.0.1:3575`), client header
`x-client: penpot-exporter/develop`, fresh Alpha and Beta sessions. Evidence
`evidence/acceptance-head.jsonl`, 21 checks, exit 0 (file name kept from the
R4 procedure):

| Check | Result |
| --- | --- |
| Legacy export, no session / invalid session | 401 `:authentication-required` |
| Job create / fetch / cancel without or with invalid session | 401 |
| Legacy export without `x-client` | 200 (endpoint does not enforce it) |
| Legacy export, body `profile-id` = Beta with Alpha cookie | 200; job record `profile-id` = Alpha |
| Authorised sync PNG, browser renderer | 200; artifact 505 B, `image/png`; owner GET 200; no session 401; Beta 404 |
| Authorised async job | 200 `queued`; owner fetch 200 `running`; Beta fetch and cancel 404; owner fetch after cancel 200 `cancelled` |

The check set matches R4. Two R4 checks were added after the first pass:
negative requests leave no job keys, and share links behave as in R4. Both
are recorded in the subsections below.

### Negative requests

`valkey-negative-head.mjs` (six requests: legacy export and job create with
no session or an invalid session, job create with a forged `profile-id`,
job fetch with no session):

| Check | Result |
| --- | --- |
| Statuses | 401, 401, 401, 401, 401, 401 |
| Job keys `penpot.exporter.*` before / after | 8 / 8, identical sorted list |
| `penpot.notification.*` list lengths before / after | unchanged (0 lists present) |

Evidence: `evidence/r6-valkey-negative-head.txt`.

### Share links

`wasm-share-head.mjs`, fresh share link on the R6 file
(`evidence/wasm-share-head-summary.json`):

| Check | Result |
| --- | --- |
| Anonymous legacy export with `share-id` | 401 `:authentication-required` |
| Anonymous job create with `share-id` | 401 `:authentication-required` |
| Authenticated Beta (not owner) export with `share-id` | 200 PNG |
| Authenticated Alpha (owner) export with `share-id` | 200 PNG |
| `is-wasm true` sync export (same script) | 200 PNG |
| `is-wasm true` job | create 200; fetch after 4 s 200 `state=ended` |

### CR-E01 - revoked or expired session

Ran the R4 scripts against the current bundle (`evidence/r6-revoke.jsonl`,
`r6-revoke-summary.json`, `r6-expire.jsonl`, `r6-expire-summary.json`):

| Step | Revoked session | Idle-expired session |
| --- | --- | --- |
| Export and job create before revoke | 200 | 200 |
| Backend `get-profile` after revoke / expiry | anonymous | anonymous |
| Exporter job create ~9 ms / ~8 ms after | **401** `:authentication-required` | **401** `:authentication-required` |
| After 60 s | 401 | 401 |

The 60 s window is closed. The first exporter call after revocation is
rejected. In the recorded Redis check, the `penpot.exporter.*` key set stayed
unchanged (8 keys before and after), and no `penpot.notification.*` lists were
present. These observations do not instrument in-process worker allocation
or prove that no job operation was attempted.
The bundle serves the no-cache resolver: `create_profile_id_resolver` in
`exporter/target/app.js` is a plain call-through with no cache atom, and the
two `penpot-exporter/` header sites (auth and wasm RPC) are present.

## WASM renderer

`r6-wasm-probe.mjs` with the fresh Alpha session, `evidence/r6-wasm-probe.jsonl`:

- `is-wasm true` legacy export: 200 PNG.
- `is-wasm true` job: create 200; job `2c9646b8-b3be-8045-8009-1afff737221a`
  ends; exporter log shows `backend="wasm"`, `state="ended"`.
- Control `is-wasm false` sync export: 200 PNG.

Proxy header trace (`logs/proxy-headers.log`, 12:59:12 UTC): `get-page` and
`get-font-variants` arrive with `xclient: penpot-exporter/develop`,
`shared: exporter ...`, `auth: Bearer ...`. Fix in `a294affd`,
`exporter/src/app/wasm/render.cljs` `rpc-headers`.

## Disposition

| Id | R4 finding | R6 result | Where fixed |
| --- | --- | --- | --- |
| D1 | Suite exits 1; harness rejection | Closed: 35/119, exit 0 | `a294affd`, `9602afd5`, `1031dc74`, CR-E03, CR-E04 |
| D2 | WASM `get-page` lacks `X-Client` | Closed: WASM sync and job 200 | `a294affd` |
| D3 | 60 s cached identity | Closed: cache removed, next call 401 | `c9187f2b` (PR #126) |
| D4 | PR #125 message mismatch | Open, maintainer record item | not in scope |

## Scope limits

- WASM artifact not rebuilt (no emcc).
- One exporter app bundle and one test bundle; no frontend rebuild (frontend
  source unchanged since the existing build).
- Single profile pair, single file with one rectangle, single proxy; not a
  capacity test.
- No change to exporter auth source in R6; the report records the tested
  state only.
- R6 file name kept for continuity with the R4 report; the content is an
  implementation validation, not an independent acceptance.
