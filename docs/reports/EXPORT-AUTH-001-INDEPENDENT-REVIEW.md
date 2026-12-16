# EXPORT-AUTH-001 independent source review — record

Reviewer: Deepseek (independent of the GapGPT author).
Candidate: `5712e1a6d5504aba711694dea24b6892bf186d2f` ("Require session identity
for legacy exports"), PR #122.
Integration state: `62f8a72f` (PR #122 squash merge), `1f100479` (PR #121
merge). The exporter tree of `5712e1a6`, `62f8a72f` and `1f100479` is identical
(verified by `git diff --stat 5712e1a6 1f100479 -- exporter`: empty).

Official PR #122 baseline: `ed1e13448a2702d819fd106c66f675defe0e3b3a`
(":books: Record STAB-003 native PNG export evidence (#120)"), the first
parent of the squash merge.

This record reconciles the review with the official PR #122 diff
(`git diff ed1e1344 62f8a72f`: 4 files, 40 insertions, 6 deletions). Earlier
intermediate commits on the PR #122 branch (`495368ab`, `477ff04f`) are not
part of the official diff and are not evidence of what PR #122 changed; they
are cited only where the text says so.

Scope: source review of authentication ordering, identity binding, share-link
compatibility, job ownership and regression coverage. No exporter source was
changed for this review.

## Official PR #122 diff

- `exporter/src/app/auth.cljs` (+5): adds `bind-legacy-export-profile-id`,
  which replaces the legacy body identity with the session identity.
- `exporter/src/app/handlers.cljs`: the legacy `handler` changes
  `auth/resolve-profile-id` to `auth/require-profile-id` and replaces the
  inline session-over-body `cond->` with `bind-legacy-export-profile-id`.
- `exporter/test/exporter_tests/auth_test.cljs` (new, 30 lines): two tests.
- `exporter/test/exporter_tests/runner.cljs` (+2): requires the new test
  namespace and adds it to `test-namespaces`.

Nothing else changes in the official diff. In particular, the job handlers
(`handlers/jobs.cljs`), `handlers/export_shapes.cljs`, and
`export_shapes_test.cljs` are identical to the baseline `ed1e1344`; the
last two appear only in intermediate commits of the PR branch and cancel out
in the final squash. At the baseline, `handlers/jobs.cljs` already took
ownership from the session and checked ownership with `auth/check-owner!`, and
`auth.cljs` already had `require-profile-id`, `resolve-profile-id` and
`check-owner!`. The official PR #122 change is therefore confined to the
legacy `POST /api/export` handler and its two new tests.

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
  These paths are unchanged from the baseline.
- Frontend `:export` and `:create-export-job` both send
  `credentials: "include"` (repo.cljs).

## Findings

### F1 — Exporter RPC calls send no `X-Client` header

`fetch-profile-id` (auth.cljs lines 47–62) does not send `X-Client` and
neither does any other exporter call (`git grep X-Client 5712e1a6 -- exporter`
is empty).

This is a **current compatibility gap**, not a regression introduced by PR
#122. The exporter has never sent `X-Client` at the integration baseline:
`git grep X-Client ed1e1344 -- exporter` is empty, the same header block is
already absent at `ed1e1344`, and the squashed PR #122 keeps it absent. The
header appears only in the intermediate PR #122 commits `495368ab` and
`477ff04f` (`git show 495368ab:exporter/src/app/auth.cljs`, lines 51 and 105),
which were dropped from the final `5712e1a6` candidate; that earlier
attribution was wrong and is corrected here.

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
every session-bearing export request is rejected as unauthenticated. The
STAB-003 run did not enable the flag, so it did not observe this.

This needs an owner decision: either the exporter must start sending
`X-Client: exporter` on its RPC calls, or the flag must be documented as
incompatible with the exporter.

### F2 — Anonymous share-link export has no session identity path

The exported code has no anonymous share-link identity path at any point in
the official diff. `handlers/handler` (legacy `POST /api/export`) now requires
a session through `require-profile-id`, and the baseline already required a
session on the job endpoints. The viewer export flow
(`ui/inspect/exports.cljs` lines 51–70; `ui/viewer/inspect.cljs` line 122)
still passes `:share-id` for a share-link viewer, and the frontend send
includes `credentials: "include"`. An anonymous share-link viewer has no
session cookie, so both `/api/export` and `/api/export/jobs` reject it with
401.

The `resolve-export-profile-id` / `anonymous-share-exports` /
`authorize-share-page` functions named in the first version of this review
existed only in the intermediate PR #122 commits (`495368ab`, `477ff04f`) and
were removed before the final `5712e1a6` candidate. They were never in the
baseline `ed1e1344` or in the official squash, so PR #122 did not remove
them; it also did not add them. The share-link tests named in F4 were likewise
intermediate-only.

PR #122's body states that anonymous share-link export remains unverified and
is not enabled by this change. This is consistent with the source. It is a
behavior change for share-link viewers relative to the historical pre-fix
behaviour on the legacy handler (where an anonymous caller could reach the
export path) and needs an explicit acceptance decision, not a silent one.

### F3 — Legacy handler order: validation before authentication

`handlers/handler` runs `export/conform-params` before `require-profile-id`.
A malformed unauthenticated request therefore gets a validation error (400)
rather than 401. This is minor, but it leaks validation behavior to
unauthenticated callers and is the opposite order from the job handlers, which
authenticate first and conform afterwards. This order predates PR #122 (the
baseline already conformed first) and PR #122 did not change it. Consider
authenticating first.

### F4 — Regression coverage is thin

`auth_test.cljs` has two tests: `require-profile-id nil` raises
`:authentication-required`, and `bind-legacy-export-profile-id` overwrites a
forged body profile. There is no test for `check-owner!`, none for the jobs
handler's session override, and no HTTP-level test for the 401. The baseline
had no auth test namespace at all, and the intermediate share-link tests
(`anonymous-share-exports`, `profile-id-for-legacy-export`,
`anonymous-share-render-uses-an-empty-session-token`) never reached the
official diff, so nothing was "deleted" by PR #122. Given that ownership and
identity are the whole point of the change, two tests are below what the
change warrants.

### F5 — Exporter test bundle: unfocused run aborts after the new test

At `5712e1a6`/`62f8a72f`/`1f100479` the exporter test bundle has **24 tests
and 70 assertions** (including the two new auth tests), matching the
per-namespace runner output. Every namespace passes alone with
`--focus exporter-tests.<ns>`:

- auth 2 tests / 2 assertions, export-artifact 5/27, export-shapes 1/2,
  http 1/1, jobs 6/17, renderer-svg 2/4, scheduler 2/5, shell 3/5,
  wasm-pool 2/7 — 24 tests / 70 assertions in total, all exit 0.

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

Source review outcome: **CHANGES_REQUESTED** for F1 (the exporter sends no
`X-Client` header, so authenticated export fails when the CSRF client-header
flag is on; this gap predates PR #122 and was not introduced by it) and F4
(thin regression coverage); F2 needs an explicit share-link decision; F3 and
F5 are minor. Runtime acceptance of the corrected flow has not been performed
here.

## Test evidence

- Environment: JDK 27, Node 24.13.1, Clojure CLI 1.12.6.1673, worktrees under
  `/tmp` (removed after the review), exporter `node_modules` shared from the
  main workspace, generated `render-wasm` artifacts copied in.
- Commands: `clojure -M:dev:shadow-cljs compile test`, then
  `PENPOT_SECRET_KEY=test-secret-key node target/tests/test.js [--focus …]`.
- Results: focused runs all exit 0 (24 tests / 70 assertions in total); full
  runs at the candidate exit 1 with the unhandled rejection; full run at
  `f41bd5a4` exit 0 (22/68).
