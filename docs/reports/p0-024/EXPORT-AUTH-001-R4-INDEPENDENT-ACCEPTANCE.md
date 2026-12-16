# EXPORT-AUTH-001-R4 Independent Executable Acceptance

Status: acceptance complete; **CHANGES REQUESTED**.
Tested commit: `46e2e463` (merge of `origin/development` `4717dbe3` into
`deepseek_develop`; tree equals `origin/development`; contains PR #125
`4717dbe3` "Restore authenticated exporter RPC requests").
Peer candidate reviewed by diff only: `8f88e259` (PR #125 head, squashed as
`4717dbe3`). No GapGPT-owned file was changed.

## Verdict

The merged exporter auth change does what its diff says: sessions resolve to a
profile id from the backend, legacy exports bind the session identity, and job
ownership follows the owner. The acceptance is still **CHANGES REQUESTED**
because:

1. **D1 - the exporter suite cannot pass.** `Ran 32 tests containing 104
   assertions. 2 failures, 0 errors.` exit 1, plus one unhandled rejection.
   Two failures come from test code (`p/mcat` argument order), so the 60 s
   resolver cache is not exercised by tests at all. The unhandled rejection
   comes from the cljs.test/promesa test harness, not from the product.
2. **D2 - the WASM renderer cannot fetch the page.** `get-page` is called with
   `X-Shared-Key` and `Authorization` but no `X-Client`; the backend's
   `client-header-check-middleware` returns 403, so every `is-wasm` export
   fails with `:wasm-render-error "get-page failed"` (sync 500, async job ends
   in `error`). This is the same defect class PR #125 fixed for
   `get-profile`, in `exporter/src/app/wasm/render.cljs` `rpc-headers`. The
   browser bitmap renderer works.
3. **D3 - CR-E01 is real.** A revoked or idle-expired session keeps its cached
   identity for up to 60 s. In that window the caller can create a job, read
   it, and delete it. A browser worker is allocated. The render itself then
   fails because the backend rejects the token. Accept it explicitly or shrink
   it; the code docstring already states the window.
4. **D4 - PR #125 message does not match its diff.** The squash message claims
   "Authorize anonymous share exports through the Backend page permission
   path", "Keep share-link render tokens compatible with the renderer
   contract" and "Bound guest share authorization requests". None of those
   paths is in the merged diff (`exporter/src/app/auth.cljs`,
   `handlers.cljs`, three test files). Anonymous share export returns 401.

Smallest correction for each is listed in "Disposition".

## Environment (Deepseek-owned, isolated)

| Component | Details |
| --- | --- |
| JDK / Node / Clojure | OpenJDK 27 `/usr/lib/jvm/java-27-openjdk`, Node v24.13.1, Clojure CLI with `JAVA_HOME` |
| emcc | not installed; WASM artifacts cannot be rebuilt here |
| PostgreSQL | 18.7, own data dir, port 5654, DB `penpot_r4` |
| Valkey | 9.1.2, port 6504 |
| Backend | 127.0.0.1:3560, flags include `enable-client-header-check-middleware` and `enable-sec-fetch-metadata-middleware` |
| Exporter | 127.0.0.1:3561, `node target/app.js`, `enable-feature-render-wasm`, shared key `exporter <key>` from backend `app.setup` |
| Proxy | 127.0.0.1:3575, same topology as the devenv nginx (exporter `/api/export*`, backend `/api*`, `/assets*`, `/ws/*`, static frontend, SPA fallback, accel redirect inside storage) |
| Accounts | `r4-alpha@example.test` and `r4-beta@example.test`, synthetic, in the run DB only |

Evidence: `~/.local/state/deepseek-export-auth-r4/{logs,evidence}`,
run scripts in `~/.local/state/deepseek-export-auth-r4/run`.

## Builds and artifact provenance

| Command | Result |
| --- | --- |
| `rm -rf exporter/target/tests && cd exporter && clojure -M:dev:shadow-cljs compile test` | exit 0, 359 files, 4 compiled, 0 warnings |
| `cd exporter && clojure -M:dev:shadow-cljs release main` | exit 0, 349 files, 181 compiled, 0 warnings, 16.07 s; `target/app.js` 11,543,967 B |
| `cd exporter && PENPOT_SECRET_KEY=test-secret-key node target/tests/test.js` | exit 1 (see D1) |

- App bundle built after the merge commit; frontend bundle built earlier from
  `7028fe19`; `git diff 7028fe19 HEAD -- frontend/src` is empty.
- WASM artifacts: `exporter/resources/wasm/render-wasm.wasm` sha256
  `3abdba6cdceb1bc0e3223c1a2524f16e3edea648b72e1ed92626bb39913831d9`,
  equal to `render-wasm/target/export/wasm32-unknown-emscripten/debug/render_wasm.wasm`,
  mtime 08:21. No stale mix: the headless worker loads this file (log
  `loading render-wasm (headless)`).
- Constraint: no emcc, so a fresh WASM build was not made and the artifact's
  provenance rests on the hash match above.

## Exporter suite

```
Ran 32 tests containing 104 assertions. 2 failures, 0 errors.
Unhandled promise rejection in exporter tests: Promise { null }
```

Per namespace: export-artifact 5/27, auth 6/10, handlers 4/26, export-shapes
1/2, http 1/1, jobs 6/17, renderer-svg 2/4, scheduler 2/5, shell 3/5,
wasm-pool 2/7. `handlers-test` passes (4 tests, 26 assertions).

Root causes, each isolated to a clean copy and reverted:

1. `auth-test` `invalid-session-resolution-is-cached-for-sixty-seconds` and
   `revoked-session-remains-cached-until-sixty-second-expiry` fail with
   `resolver test failed: TypeError: f.call is not a function`. The tests pass
   `(p/mcat (fn [...] ...))` in a thread; promesa 12.0.1 `mcat` takes `(f, p)`.
   The failure is swallowed by the test `p/catch`, so it reads as a resolver
   failure. The cache TTL is not tested.
2. `renderer_svg_test.cljs:62` returns `(done)` (nil) from a `p/mcat` callback,
   which then rejects with `TypeError: expected thenable`. Run alone with
   `--focus exporter-tests.renderer-svg-test` it is the only unhandled
   rejection.
3. `Unhandled promise rejection ... Promise { null }`: the compiled test body
   returns `run_block`'s return value, which is the pending native Promise of
   the next async test; promesa adopts it, so a later rejection reports that
   Promise. Reproduced outside the repo with a 3-line thenable. It fires once
   an `export-artifact-test` renders; removing `http-test` or `wasm-pool-test`
   from the run removes it. PR #125's runner change turns a silent abort into a
   reported failure (exit 1); it does not fix the harness.

## Runtime acceptance

All requests through the proxy (`http://127.0.0.1:3575`), client header
`x-client: penpot-exporter/develop`, fresh Alpha session. Evidence
`evidence/acceptance.jsonl`, `acceptance-summary.json`, `valkey-negative.json`,
`wasm-share.jsonl`, `wasm-probe.jsonl`, `cr-e01*.jsonl`.

| Check | Result |
| --- | --- |
| Legacy export, no session | 401 `:authentication-required` |
| Legacy export, invalid session | 401 |
| Job create / fetch / cancel without or with invalid session | 401 |
| Body `profile-id` = Beta with Alpha cookie | 200, job record `profile-id` = Alpha |
| Authorised sync PNG, browser renderer | 200; `export-owner.png` 505 B, 240x160 RGB PNG; owner GET 200 `image/png`; no session 401; Beta 404 |
| Authorised async job | 200 `queued`, owner sees `running` then `ended`; Beta GET/DELETE 404; owner DELETE 200 `cancelled` |
| Negative requests create no job or publish nothing | 37 job keys and notification list lengths unchanged before/after six 401 requests |
| `x-client` on exporter endpoints | not enforced (200 without it); backend RPC returns 403 without it; exporter's `get-profile` sends it |
| `sec-fetch-metadata-middleware` | backend POST with `sec-fetch-site: cross-site` returns 403 |
| Anonymous share-link export (`share-id`) | 401 for legacy export and job create; no guest bypass |
| Authenticated Beta with Alpha's `share-id` | 200, render succeeds (share permission path) |
| History | request order is auth, then `conform-params`, then bind; old order fixed |

### CR-E01 - cached identity after revocation or expiry

Warm the cache with an authorised call, then revoke (delete the
`http_session_v2` row, what logout does) or expire the session (`modified_at`
8 days old). Results:

| Step | Revoked session | Idle-expired session |
| --- | --- | --- |
| Backend `get-profile` | anonymous | anonymous |
| Exporter job create at +16 ms / +7 ms | 200 `queued`, `profile-id` Alpha | 200 `queued` |
| Exporter job fetch | 200 `running` | 200 |
| Render outcome | job ends `error` (browser page cannot load after backend rejects the token); worker was allocated | not rendered |
| After 60 s TTL | POST export and job create 401 | 401 |

Implication: for at most 60 s a revoked or expired token can create, read and
cancel that profile's jobs and occupy a worker. It cannot render, cannot read
another profile's jobs, and cannot use the backend. The code docstring records
this window; accept it as a documented bound or shorten the TTL.

### WASM renderer

`wasm-probe.mjs` with a fresh Alpha session:

- `is-wasm true` legacy export: 500 `{:type :server-error :code
  :wasm-render-error :hint "get-page failed"}`.
- `is-wasm true` job: create 200, job ends `error`, `error "get-page failed"`.
- Control `is-wasm false` sync export in the same run: 200 PNG.

Proxy header trace of the failing call: `/api/rpc/command/get-page` arrives at
the proxy with `X-Shared-Key` and `Authorization` and **no** `x-client`. Direct
replay of the same call with `x-client` added returns 200; without it 403.
`exporter/src/app/wasm/render.cljs` `rpc-headers` has only `Content-Type`,
`X-Shared-Key`, `Authorization`; `auth.cljs` `profile-request-headers` has
`X-Client`. The backend `client-header-check` rejects the request before auth.

## Native STAB-004 specs

Run on the same isolated runtime, proxy with WebSocket tunnel, onboarding
enabled, Alpha session saved before onboarding checked via the helper. One
spec per run, `npx playwright test --config playwright/logos-native.config.js
ui/specs/<spec>.spec.js`:

| Spec | Result |
| --- | --- |
| `logos-native-undo-redo-acceptance.spec.js` | pass, 13.1 s, exit 0 |
| `logos-native-acceptance.spec.js` | pass, 22.6 s, exit 0 |
| `logos-native-dashboard-cleanup-acceptance.spec.js` | pass, 4.5 s, exit 0 |
| `logos-native-dashboard-hierarchy-acceptance.spec.js` | pass, 8.4 s, exit 0 |
| `logos-native-file-cards-acceptance.spec.js` | pass, 10.9 s, exit 0 |
| `logos-native-overlay-acceptance.spec.js` | pass, 7.1 s, exit 0 |
| `logos-native-project-cards-acceptance.spec.js` | pass, 14.1 s, exit 0 |

Logs: `logs/native-*.log`.

## Disposition

**CHANGES REQUESTED.**

| Id | Correction (smallest) |
| --- | --- |
| D1 | Fix `p/mcat` argument order in `auth_test.cljs` so the two TTL tests pass; return a promise or adjust `renderer_svg_test.cljs:62`; make the runner await nested test promises and drop the unhandled rejection. Re-run the full suite to exit 0. |
| D2 | Add `"X-Client" (str "penpot-exporter/" (:full cf/version))` to `exporter/src/app/wasm/render.cljs` `rpc-headers`, matching `auth.cljs`, and re-run the WASM probe. Until then, treat `feature-render-wasm` as unsupported under `client-header-check-middleware`. |
| D3 | Record the 60 s window as accepted, or shorten the cache TTL. |
| D4 | Reword the PR #125 message to the merged diff, or land the share-link work it describes. |

## Scope limits

- WASM artifact not rebuilt (no emcc).
- One exporter app bundle and one test bundle; no frontend rebuild (frontend
  source unchanged since the existing build).
- Single profile pair, single file with one rectangle, single proxy; not a
  capacity test.
- No change to exporter auth source.
