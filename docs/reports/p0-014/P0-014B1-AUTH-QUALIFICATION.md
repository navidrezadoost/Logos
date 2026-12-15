# P0-014B1 Fresh Authentication & Trusted Browser Qualification

**Status: COMPLETE — BROWSER AUTHENTICATION VERIFIED IN ISOLATION (P0-014B1-R3)**

The R1/R2 sections below record the earlier partial runs and their blockers.
The R3 section at the end records the resumed run that recovered the pinned
Skia input, completed the qualified frontend build, and passed the isolated
browser authentication and governance acceptance.

This run used only isolated synthetic accounts and an isolated PostgreSQL/Valkey
runtime. It did not contact or modify Live. The starting commit was
`74f4e307977f132f3b06fa011bd5abe4c92281b9`, on branch
`logos/p0-014b1-auth-qualification` in `/tmp/logos-p0-014b1-auth`.

## Authentication findings

The native `login-with-password` handler returns `wrong-credentials` when the
normalized email has no profile, the profile is inactive or deleted, or the
password check fails. A profile without a password receives the distinct
`account-without-password` result, and a blocked profile receives
`profile-blocked`. Successful login creates a server-side session and returns
the signed session cookie. The relevant code is in
`backend/src/app/rpc/commands/auth.clj` and `backend/src/app/http/session.clj`.

The prior release report does not establish whether the historical test
identities were created only in the isolated database or whether matching
normal-login identities existed in Live. It also does not preserve an HTTP
request/response trace for the failed Live attempt. Therefore the specific
historical identity mismatch remains unproven. A valid isolated login shows the
handler and runtime can authenticate eligible accounts; it does not identify
the state of either Live account.

The earlier `ERR_BLOCKED_BY_CLIENT` is a browser-side network error, not an
HTTP response from Penpot. The available evidence does not identify a specific
extension or browser policy as its cause. No browser security control was
changed. Host Chrome for Testing is installed as version `156.0.8078.4`, but
the qualified frontend could not be built, so a browser login against this
runtime was not run. The R1 build attempts and exact blocker are recorded
below.

## Isolated runtime and HTTP evidence

The runtime used PostgreSQL 18.6 in the isolated container at host port 5544,
database `penpot_p014b1_auth`, Valkey at host port 6388/database 14, and backend
HTTP bound to `127.0.0.1:6073` with public URI `http://localhost:6073`. Its
source was the starting commit above. The migration ledger reached 180 rows,
ending at `0165-add-logos-branch-review-merge`. The temporary backend was
stopped after the checks.

Effective feature flags included password login, registration with email
verification disabled for synthetic account setup, Organizations,
Organization Projects, Branches, and Branch Reviews. The backend worker,
admin console, API documentation, OpenAPI documentation, SMTP, webhooks, and
REPL interfaces were disabled. The `readyz` endpoint returned HTTP 200 while
the temporary backend was running.

Focused HTTP and auth tests:

- `rpc-logos-main-merge-http-test`: 3 tests, 34 assertions, 0 failures. The
  test creates two synthetic profiles, performs separate normal
  `login-with-password` requests, grants User B Project access, has B approve
  A's review, and has A execute the approved Main merge. It verifies requester
  and reviewer separation, direct Main-write denial, merge revision and audit
  evidence. The first run failed only its environment assertion because the
  PostgreSQL container reports internal port 5432; rerun with the expected
  server port set to 5432 passed.
- `rpc-auth-test`: 12 tests, 49 assertions, 0 failures. This covers session
  deletion on logout, cookie clearing, session replay denial, and login
  lockout behavior. These are focused backend tests, not a browser logout and
  reauthentication flow.

Both suites ran against the newly created isolated database. No credentials,
password hashes, cookie values, or session tokens were recorded in this report.

## Browser blocker and next check

The host Chrome version alone is not browser acceptance evidence. R1 recovered
the frontend dependencies. R2 recovered the pinned Emscripten and Rust
toolchains, but the renderer build stopped at the pinned Skia inputs documented
below.

For Live acceptance, the operator must separately provide two valid,
authorized Live test identities or authorize normal account management, and
provide the approved trusted-browser route. Do not use old sessions as fresh
login evidence. Isolated success does not authorize Live activation.

## Worktree and closeout

The temporary isolated backend is stopped; the isolated database and container
data were preserved. No push, Live migration, deployment, or feature activation
occurred. The original checkout's tracked files and Git index were not changed.
During earlier dependency setup, an initial temporary symlink caused pnpm to
update ignored dependencies in the original checkout; that attempt was
stopped, and no tracked files or staged index entries changed.

## P0-014B1-R1 frontend recovery

The task worktree was populated from a copy of the existing trusted pnpm
content store. A read-only index check confirmed that the three pinned Penpot
Git dependencies matched the frozen lockfile integrity records. Then
`pnpm install --offline --frozen-lockfile` completed for all six workspace
projects, reusing all 927 packages without changing the lockfile or package
versions. No unverified mirror was used.

The asset build exposed an undefined Sass token in the pre-existing Branch
merge dialog (`deprecated.$s-600`). The spacing map has no such token. The
dialog now uses `min(37.5rem, 90vw)`, retaining a 600px maximum width while
fitting narrow viewports. `pnpm run build:app:assets` completed, and
`pnpm run check-fmt:scss` plus `pnpm run lint:scss` passed.

The ClojureScript compile stopped because
`app/render_wasm/api/enums.cljs` imports generated `shared.js`. The documented
generator, `render-wasm/build frontend`, sources
`/opt/emsdk/emsdk_env.sh`; that file is absent in this environment. No
generated replacement was fabricated. No qualified application bundle was
available for Playwright or host Chrome. The earlier `ERR_BLOCKED_BY_CLIENT`
remains unassigned to a specific extension or policy; that browser-side result
contains no server HTTP status, and no trusted-browser request was made in
this rerun.

### Remaining blockers

- Restore access to the exact pinned Skia binary release asset or the pinned
  Skia source archive through the approved GitHub endpoints, then build
  `shared.js` and compile this exact worktree's frontend.
- Run fresh UI registration/login and the two-user browser acceptance against
  the isolated backend. Capture origin, browser version, console failures,
  HTTP statuses, and cookie attributes without cookie values. Exercise
  logout/reauthentication, CSRF/origin behavior, Project grants versus
  Organization membership, revocation, unauthorized navigation, and Review
  approval and execution. Existing HTTP tests do not replace this evidence.
- For Live acceptance, the operator must separately provide two valid,
  authorized Live test identities and the approved trusted-browser route.
  The historical Live identity mismatch and `ERR_BLOCKED_BY_CLIENT` cause
  remain unproven without identity provenance and the original browser trace.

No dependency lockfile changed. The temporary backend remained stopped,
isolated database/container data was preserved, and no Live service, data,
credential, or deployment was used.

## P0-014B1-R2 WASM toolchain recovery

The accepted build contract comes from `render-wasm/build` and
`render-wasm/_build_env`. The build targets `wasm32-unknown-emscripten`, pins
Rust 1.91.0, and uses the Skia 0.93.1 binary cache identified by build ID
`319323662b1685a112f5`. The renderer's `shared.js` enum bridge and the emitted
`render-wasm.js`/`.wasm` files are produced together by `./build frontend`.
The bridge must be generated from the same Rust source build as the matching
WASM binary. The app also bundles a worker variant of the generated JavaScript.

`/opt/emsdk` is installed by the repository's `docker/devenv/Dockerfile`; it
is a dev-container path, not a requirement for every host. That Dockerfile
pins Emscripten 4.0.6 and a default Rust 1.99.0. The renderer's own setup
selects Rust 1.91.0. The isolated host had no Emscripten installation, and
the previous build script always sourced `/opt/emsdk/emsdk_env.sh`. The build
script now accepts `EMSDK_ROOT` and checks for `emsdk_env.sh` before sourcing
it. `_build_env` now accepts an `EM_CACHE` override so separate builds can use
their own generated cache. Defaults remain compatible with the dev container.

Toolchain provenance:

- Dev image: local `penpotapp/devenv` image ID
  `sha256:ca4fa35224efde2424d564044fad46b585816e0ecbd210d98b3484facd55fcb4`,
  repository digest
  `sha256:47f60262ec3a3098347eddb7308cf17fe7b4ab53e85cb911693843881b7b3013`.
- Emscripten: 4.0.6, upstream SDK commit
  `708dcbcc9ee23bc7d2dad44fc90db377e38b771c`; `emcc --version` reported
  `4.0.6 (1ddaae4d2d6dfbb678ecc193bc988820d1fc4633)`.
- Rust: 1.91.0 (`f8297e351`, dated 2025-10-28), installed by rustup from the
  signed official channel into `/tmp/logos-p014b1-toolchain/rustup`; the
  `wasm32-unknown-emscripten` standard library is installed. No global SDK or
  Rust configuration was changed.
- Cargo cache: a task-local copy under
  `/tmp/logos-p014b1-toolchain/cargo`. Forty-eight missing `.crate` archives
  were fetched from `static.crates.io`; each SHA-256 matched the checksum in
  `render-wasm/Cargo.lock`. The Cargo lockfile did not change.
- Emscripten cache and build lock used task-local paths under
  `/tmp/logos-p014b1-toolchain`.

The SDK was copied from the existing image without changing image or system
configuration:

```sh
docker create --name logos-p014b1-sdk-source ca4fa35224ef
docker cp logos-p014b1-sdk-source:/opt/emsdk \
  /tmp/logos-p014b1-toolchain/emsdk
```

Rust was installed only under task-local homes:

```sh
PATH=/tmp/logos-p014b1-toolchain/cargo/bin:/usr/bin:/bin \
RUSTUP_HOME=/tmp/logos-p014b1-toolchain/rustup \
CARGO_HOME=/tmp/logos-p014b1-toolchain/cargo \
rustup toolchain install 1.91.0 --profile minimal \
  --target wasm32-unknown-emscripten
```

The build was invoked from `render-wasm/` with the repository's native script:

```sh
PATH=/tmp/logos-p014b1-toolchain/cargo/bin:\
/home/navidrezadoost/.nvm/versions/node/v24.13.1/bin:/usr/bin:/bin \
RUSTUP_HOME=/tmp/logos-p014b1-toolchain/rustup \
CARGO_HOME=/tmp/logos-p014b1-toolchain/cargo \
EMSDK_ROOT=/tmp/logos-p014b1-toolchain/emsdk \
EM_CACHE=/tmp/logos-p014b1-toolchain/emsdk-cache \
RENDER_WASM_LOCK_FILE=/tmp/logos-p014b1-toolchain/build.lock \
CARGO_NET_OFFLINE=true \
./build frontend
```

The SDK directory was copied from the local, pinned dev image and its upstream
commit and compiler version were verified before use. The build successfully
passed Rust/toolchain setup, target setup, and the locked `render-wasm`
workspace package install. It stopped in `skia-bindings 0.93.1`:

- The configured Skia release asset at the exact URL in `_build_env` failed
  with curl error 35, `Recv failure: Connection reset by peer`.
- The crate's fallback then tried
  `https://codeload.github.com/rust-skia/skia/tar.gz/m145-0.92.0`; that pinned
  source download failed with the same error.
- The host had no verified local copy of either input. No mirror, source
  revision, or prebuilt renderer output was substituted.

No renderer artifacts were emitted: `shared.js`, `render-wasm.js`,
`render-wasm.wasm`, and the worker output are absent in the task worktree. The
frontend ClojureScript build therefore remains blocked at the generated
`shared.js` import. The earlier asset build and Sass lint/format checks passed
in R1, but there is no complete frontend bundle for browser testing.

Build reproducibility has been partially verified: tool versions, Rust target,
package lock, build ID, input URL, worktree paths, and generated-output paths
are known. A complete output build and repeatability comparison cannot be
claimed until the pinned Skia input is available.

Validation: `bash -n render-wasm/build render-wasm/_build_env`,
`shellcheck --severity=error render-wasm/build render-wasm/_build_env`, and
`git diff --check` passed. The default ShellCheck run reports existing
`SC2124`/`SC2086` warnings on unchanged `_build_env` lines. Frontend bundle
compilation and browser tests were not run because the renderer build emitted
no matching artifacts.

**Result: P0-014B1-R2 PARTIAL — EXACT BLOCKERS.** Emscripten 4.0.6 and Rust
1.91.0 were recovered in task-local paths. The pinned Skia binary and source
downloads failed at their official endpoints, so no matching WASM/JS pair was
generated and no fresh browser authentication or governance acceptance was
run. The historical Live identity mismatch and `ERR_BLOCKED_BY_CLIENT` cause
remain unproven.

## P0-014B1-R3 Skia recovery, build, and browser acceptance

This run resumed from the verified R2 state. The starting commit was
`dcfe0ef63943696239e11ad89ee4b9b8aabb8fc9`, on branch
`logos/p0-014b1-auth-qualification` in `/tmp/logos-p0-014b1-auth`. The run used
only synthetic accounts and an isolated PostgreSQL/Valkey runtime. It did not
contact or modify Live.

### Skia input provenance

The R2 curl failures were a transport artifact: curl connected directly, while
git already used the local HTTP proxy `http://127.0.0.1:18889` (git config
`http.https://github.com.proxy`). Through that proxy the official pinned
release asset returned HTTP 200. No mirror, alternate version, or TLS change
was used.

- Asset URL: `https://github.com/penpot/skia-binaries/releases/download/0.93.1/skia-binaries-319323662b1685a112f5-wasm32-unknown-emscripten-gl-svg-textlayout-binary-cache-webp.tar.gz`
- Size: 16,697,945 bytes.
- SHA-256: `930a88fc283673426bcc328e027b1e971f898123e3867ff2ef04b8d03a434f1d`.
- Archive `tag.txt`: `0.93.1`. Archive `key.txt`: `319323662b1685a112f5`,
  which matches the pinned build ID in `render-wasm/_build_env`.
- Local cache: `/home/navidrezadoost/.cache/logos-p014b1-r3/skia-cache/skia-binaries.tar.gz`.

The renderer build read the verified archive through a literal
`SKIA_BINARIES_URL=file://.../skia-binaries.tar.gz`. `skia-bindings` unpacked
the prebuilt libraries; it did not compile Skia from source.

### Toolchain

Task-local, under `/home/navidrezadoost/.cache/logos-p014b1-r3`:

- Emscripten 4.0.6 (`emcc 4.0.6 (1ddaae4d...)`), copied from dev image
  `ca4fa35224ef`.
- Rust 1.91.0 (`f8297e351`) with target `wasm32-unknown-emscripten`.
- JDK 27 at `/usr/lib/jvm/java-27-openjdk` (host Java 21 rejects
  `--sun-misc-unsafe-memory-access=allow`).
- Node v24.13.1 and pnpm 12.16.1.

Cargo and pnpm used the same local proxy for their GitHub fetches;
`CARGO_HTTP_MULTIPLEXING=false` avoided cargo HTTP/2 timeouts. The Cargo and
pnpm lockfiles did not change.

### Renderer and frontend build

`./build frontend` in `render-wasm/` exited 0 and emitted the matching pair:

- `frontend/resources/public/js/render-wasm.js` (295,099 bytes).
- `frontend/resources/public/js/render-wasm.wasm` (45,967,797 bytes).
- `frontend/resources/public/js/worker/render.js` (278,539 bytes).
- `frontend/src/app/render_wasm/api/shared.js` (4,069 bytes).

The frontend compiled from the same worktree:

- `pnpm run build:app:main` — 0 warnings.
- `pnpm run build:app:libs` — 0 errors.
- `pnpm run build:app:assets` — OK.

Generated outputs are gitignored; `git status` stayed clean.

### Format and lint

- `pnpm run check-fmt:js`, `check-fmt:scss`, and `lint:scss` passed.
- `clj-kondo` reported 0 errors and 9 pre-existing warnings.
- `cljfmt check` flagged 7 files. All 7 were last changed by earlier branch
  commits (`b4d2efc006`, `ff48364e6d`, `147801d85f`, `f0c3e97219`,
  `f19c8e41bd`, `18eabba3b0`), not by R3. R3 changed no source, so these
  deviations are inherited from the candidate revision:
  `frontend/src/app/main/ui/dashboard/projects.cljs`,
  `placeholder.cljs`, `deleted.cljs`,
  `backend/src/app/rpc/commands/files_share.clj`,
  `backend/test/backend_tests/rpc_organization_project_permissions_test.clj`,
  `rpc_organization_project_isolated_test.clj`, and
  `rpc_logos_organizations_test.clj`.

### Isolated runtime

- PostgreSQL database `penpot_p014b1_r3` in container
  `logos-p013d-r1-postgres` (127.0.0.1:5544).
- Valkey `logos-p013d-r1-valkey` (127.0.0.1:6388), logical database 13.
- Backend bound to `127.0.0.1:6073`, public URI `http://localhost:3449`.
- Same-origin harness served `frontend/resources/public` at
  `http://localhost:3449` and proxied `/api`, `/assets`, `/internal`, and
  `/ws` to the backend.
- Flags included Organizations, Organization Projects, Branches, Branch
  Reviews, account lockout, and audit log. Two CSRF middlewares were enabled
  for this run: `enable-client-header-check-middleware` and
  `enable-sec-fetch-metadata-middleware`. `readyz` returned HTTP 200.

Two fresh synthetic accounts were created through the normal
prepare/register flow: `r3-alpha@example.test` and `r3-beta@example.test`.

### Browser acceptance

Chromium 156.0.8078.4 (Chrome for Testing) ran headless against the harness.
All 43 checks passed. Results, without cookie values:

- Login and render: alpha logged in from `/` and reached
  `/?screen=dashboard-recent`; the dashboard rendered (17,245 chars of app
  HTML), origin `http://localhost:3449`, no positive-flow console errors.
- Cookie: `auth-token` was `HttpOnly`, `SameSite=Lax`, `Secure=false`,
  `Path=/`, and hidden from `document.cookie`.
- Session: `get-profile` returned 200 with the alpha email; no
  `access-control-allow-origin` header; the beta session was independent and
  the two tokens differed.
- CSRF: a main-API call without `x-client` returned 403; the same call with
  `x-client` returned 200.
- Logout and reauthentication: `logout` with the body `profile-id` returned
  200 and cleared the cookie; a reload redirected to `/?screen=auth-login`;
  a fresh login reauthenticated as alpha.
- Organization and Project boundaries: beta, before any grant, got 404 for
  alpha's file and for creating a Project in alpha's Organization.
- Two-user Review, Approval, and Main Merge: alpha created an Organization,
  Project, file, and branch; beta could not read until alpha granted
  `project-owner`; alpha edited the branch; alpha created the review and
  assigned beta; merge before approval returned 400; beta approved; Main
  stayed at the pre-merge revision after approval; alpha merged with status
  `ok` and `new-target-revn` one higher; Main's revision incremented.
- Direct Main-write denial: a native `update-file` against Main returned 400
  with code `main-protected`, both for alpha and for beta as Project owner.

### Notes for future runs

- The assets build does not emit `js/config.js`; it is a deploy-time template.
  The isolated harness generated it with the Logos feature flags.
- Root routing is query-string based (`/?screen=...`). Deep-linking `/login`
  reloads in a loop; start at `/`.
- `logout` clears the cookie only when the body carries the session
  `profile-id`; the frontend already sends it.

### Boundaries and closeout

`git diff --check` passed. No push, Live migration, deployment, feature
activation, or destructive cleanup occurred. The isolated database and
container data were preserved; the temporary backend and harness were stopped
after the run. Deepseek's worktree, Live data, credentials, and production
sessions were not accessed.

**Result: P0-014B1-R3 COMPLETE — BROWSER AUTHENTICATION VERIFIED IN ISOLATION.**
