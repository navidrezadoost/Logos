# EXPORT-AUTH-001 independent source review — record

Reviewer: Deepseek (independent of the GapGPT author).
Candidate: `5712e1a6d5504aba711694dea24b6892bf186d2f` ("Require session identity
for legacy exports"), PR #122.
Integration state: `62f8a72f` (PR #122 merge), `1f100479` (PR #121 merge). The
exporter tree of `5712e1a6`, `62f8a72f` and `1f100479` is identical (verified
by `git diff --stat 5712e1a6 1f100479 -- exporter`: empty).

Scope: source review of authentication ordering, identity binding, share-link
compatibility, job ownership and regression coverage. No exporter source was
changed for this review.

## Changed files

- `exporter/src/app/auth.cljs`
- `exporter/src/app/handlers.cljs`
- `exporter/src/app/handlers/export_shapes.cljs`
- `exporter/test/exporter_tests/auth_test.cljs` (new)
- `exporter/test/exporter_tests/export_shapes_test.cljs`
- `exporter/test/exporter_tests/runner.cljs`

## What the candidate does

- Legacy `POST /api/export` (`handlers/handler`, handlers.cljs line 87): calls
  `export/conform-params` first (line 93), then `auth/require-profile-id
  auth-token` (line 95) and replaces the body identity with the session
  identity through `auth/bind-legacy-export-profile-id` (line 98, auth.cljs
  line 79).
- `auth/require-profile-id` (auth.cljs line 84) resolves the token through
  `resolve-profile-id` and raises `:authentication` /
  `:authentication-required` when it is nil.
- Job endpoints (`handlers/jobs.cljs`): `create` (line 20), `fetch` (line 38)
  and `cancel` (line 47) all start with `require-profile-id`; `fetch` and
  `cancel` check ownership with `auth/check-owner!` (auth.cljs line 95).
  Creation takes the profile id from the session and conforms afterwards.
- Frontend `:export` and `:create-export-job` both send
  `credentials: "include"` (repo.cljs).

## Findings

### F1 — `X-Client` header removed from exporter RPC calls

`fetch-profile-id` (auth.cljs lines 47–62) no longer sends
`X-Client: exporter`. The header was present before the candidate
(`git show 495368ab:exporter/src/app/auth.cljs`, lines 51 and 105) and is now
absent everywhere in the exporter (`git grep X-Client 5712e1a6 -- exporter` is
empty).

The backend applies `sec/client-header-check` to the RPC route
`/api/rpc/command/:method-name` (backend `rpc.clj` lines 543–547) when the
`client-header-check-middleware` flag is enabled. That middleware returns 403
when `x-client` is missing (`http/security.clj` lines 41–50). `get-profile` is
part of that route's method set (`resolve-methods` includes
`app.rpc.commands.profile`, rpc.clj line 412). The flag is off by default
(`common/flags.cljc` default list) and is enabled with
`enable-client-header-check-middleware`; the release qualification flags
enabled it (`docs/reports/p0-017/…`, section 14). With that flag enabled, the
exporter's `get-profile` call returns 403, `fetch-profile-id` returns nil, and
every session-bearing export request would be rejected as unauthenticated.
The STAB-003 run did not enable the flag, so it did not observe this. Earlier
commits also sent the same header on the anonymous share-link `get-page`
authorization call.

This needs an owner decision: either the exporter must keep sending
`X-Client: exporter` on its RPC calls, or the flag must be documented as
incompatible with the exporter.

### F2 — Anonymous share-link export is disabled, by design but unverified

The candidate replaces the parent's `resolve-export-profile-id` /
`anonymous-share-exports` / `authorize-share-page` path with a session-only
requirement, and reverts `prepare-exports` `:token` from `(or token "")` back
to `token` (export_shapes.cljs line 180). The viewer export flow
(`ui/inspect/exports.cljs` lines 51–70; `ui/viewer/inspect.cljs` line 122)
still passes `:share-id` for a share-link viewer, and the frontend send
includes `credentials: "include"`. An anonymous share-link viewer has no
session cookie, so under the candidate both `/api/export` and
`/api/export/jobs` reject it with 401.

PR #122's body already states that anonymous share-link export remains
unverified and is not enabled by this change. This is consistent with the
source. It is a behavior change for share-link viewers and needs an explicit
acceptance decision, not a silent one.

### F3 — Legacy handler order: validation before authentication

`handlers/handler` runs `export/conform-params` before `require-profile-id`.
A malformed unauthenticated request therefore gets a validation error (400)
rather than 401. This is minor, but it leaks validation behavior to
unauthenticated callers and is the opposite order from the job handlers, which
authenticate first and conform afterwards. Consider authenticating first.

### F4 — Regression coverage is thin

`auth_test.cljs` has two tests: `require-profile-id nil` raises
`:authentication-required`, and `bind-legacy-export-profile-id` overwrites a
forged body profile. There is no test for `check-owner!`, none for the jobs
handler's session override, and no HTTP-level test for the 401. The candidate
also deleted the parent's share-link tests (`anonymous-share-exports`,
`profile-id-for-legacy-export`, `anonymous-share-render-uses-an-empty-session-token`)
without replacement. Given that ownership and identity are the whole point of
the change, this coverage is below what the change warrants.

### F5 — Exporter test bundle: unfocused run aborts after the new test

At `5712e1a6`/`62f8a72f`/`1f100479` the exporter test bundle has 27 tests
(including the two new auth tests). Every namespace passes alone with
`--focus exporter-tests.<ns>`:

- auth 2/2, jobs 6/17, export-artifact 5/27, export-shapes 1/2, http 1/1,
  renderer-svg 2/4, scheduler 2/5, shell 3/5, wasm-pool 2/7 — all exit 0.

The unfocused `node target/tests/test.js` run aborts with
`UnhandledPromiseRejection` (`reason "#<Promise>"`) before printing the
summary, on every attempt (three times at the candidate, once in a fresh
worktree at `1f100479`). The same full run passes at `f41bd5a4` (pre-change
tree, 22 tests / 68 assertions, exit 0). Diagnostic builds: removing
`exporter-tests.auth-test` from the runner's list returns to the passing 22/68
full run; the abort reproduces with only the auth test in the list, and with a
synchronous variant that calls `require-profile-id nil` and swallows the
rejection. This is an exporter test harness issue with the new auth test in
the combined run, not a failing assertion, but the full suite must be green
before the coverage in F4 can be trusted.

## Verified and found sound

- Session identity overrides the body identity in the legacy handler
  (`bind-legacy-export-profile-id`).
- Job creation takes ownership from the session; fetch and cancel compare the
  job's profile with the session profile through `check-owner!` and raise
  `:not-found` / `:object-not-found`.
- Error mapping: `:authentication` → 401, `:not-found` → 404, validation → 400
  (`handlers/on-error`).

## Conclusion

Source review outcome: **CHANGES_REQUESTED** for F1 (missing `X-Client`
header breaks authenticated export when the CSRF client-header flag is on) and
F4 (thin regression coverage); F2 needs an explicit share-link decision; F3
and F5 are minor. Runtime acceptance of the corrected flow has not been
performed here.

## Test evidence

- Environment: JDK 27, Node 24.13.1, Clojure CLI 1.12.6.1673, worktrees under
  `/tmp` (removed after the review), exporter `node_modules` shared from the
  main workspace, generated `render-wasm` artifacts copied in.
- Commands: `clojure -M:dev:shadow-cljs compile test`, then
  `PENPOT_SECRET_KEY=test-secret-key node target/tests/test.js [--focus …]`.
- Results: focused runs all exit 0 (counts above); full runs at the candidate
  exit 1 with the unhandled rejection; full run at `f41bd5a4` exit 0 (22/68).
