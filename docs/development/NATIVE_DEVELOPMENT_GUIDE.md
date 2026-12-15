# Native development guide

Use only `$HOME/Documents/Github/Logos` as the Logos product
source. Preserve the Penpot application while migrating it. Do not use Docker
for builds, runtime, or tests. Do not create a parallel editor.

## Verified toolchain

This is the toolchain observed on the accepted Linux host; it is not a claim
that every version is a project-wide upstream pin.

| Tool | Observed version / requirement |
|---|---|
| OS | Linux x86_64 |
| Java | Runtime launched with `/usr/lib/jvm/java-27-openjdk/bin/java` (Java 27); system default command reported OpenJDK 21.0.12.1 |
| Clojure CLI | 1.12.5.1664 |
| Node.js | NVM 24.22.3 for exporter/build/browser tooling; system Node 26.10.0 was not used for that run |
| pnpm | 12.16.1, pinned in frontend and exporter package metadata |
| PostgreSQL | 18.6, task-owned native cluster |
| Valkey | 9.1.2, task-owned native server |
| Nginx | 1.30.5, task-owned native binary |
| Rust | 1.93.0 with rustfmt 1.8.0-stable for the isolated qualified crates |
| Browser | Chromium for Testing 156.0.8078.4; Playwright package installed as 1.62.1 |
| Renderer | EMSDK/Emscripten and Skia are needed for an independent renderer build; native reproducibility is not yet qualified |

PostgreSQL and Valkey binaries/configs, Nginx, browser data, and PostgreSQL
data are task-owned under `$HOME/.local`. Preserve those directories. Do not
run `initdb` over the existing cluster. The tested browser tooling used the
Playwright browser path
`$HOME/.local/state/logos-penpot-native/playwright-browsers`; that cache has
compatibility links because the requested Chromium download returned HTTP 403.

## Install pinned JavaScript dependencies

With Node 24.22.3 active, from the relevant package directory:

```sh
pnpm install --frozen-lockfile
```

The accepted source state had frozen frontend and exporter dependencies
installed. Do not update lockfiles as part of setup. The browser test observed
Playwright 1.62.1 in `exporter/node_modules` although package metadata asks for
1.63.0; do not claim those versions are identical.

## Build commands observed for this source

For the frontend build, select the pinned Node and Java versions and put the
system tools before `$HOME/.local/bin`. The local `rsync` wrapper needs
`flatpak-spawn`, which is unavailable in the native shell; `/usr/bin/rsync`
works:

```sh
source "$HOME/.nvm/nvm.sh"
nvm use 24.22.3
export JAVA_HOME=/usr/lib/jvm/java-27-openjdk
export PATH="$HOME/.nvm/versions/node/v24.22.3/bin:$JAVA_HOME/bin:/usr/bin:/bin:$PATH"
cd "$HOME/Documents/Github/Logos"
./scripts/ci --build frontend
```

From `frontend/`, the successful prior native build used:

```sh
pnpm run build:app:main
pnpm run build:app:worker
pnpm run build:app:libs
```

From `exporter/`:

```sh
pnpm run build:app
```

These application builds completed on the accepted host. `frontend` static
output is served by Nginx; there is no standalone frontend dev server in this
runtime. `pnpm run build:wasm` invokes `../render-wasm/build frontend`, but an
independent renderer rebuild is blocked by missing/retrieval-failing EMSDK
inputs. Keep the existing verified WASM files. Do not delete generated output
or change renderer artifacts until a reproducible replacement passes browser
acceptance.

## Native data services

The accepted task-owned cluster already exists. Connect to database `penpot`
on `127.0.0.1:5433`; its database role is `penpot`. The development cluster
uses local trust for its loopback connection. Valkey is on `127.0.0.1:6380`.
For first-time setup, follow Penpot's backend configuration and initialize a
new dedicated data directory only after confirming it does not already exist.
Never point initialization at shared PostgreSQL data.

This acceptance did not run `initdb` or `createdb`: it used the existing
task-owned cluster and database. The observed preparation sequence was to
start that cluster with `pg_ctl`, verify it with `pg_isready`, then start the
Penpot backend. Backend startup connected to PostgreSQL and applied/confirmed
the Penpot schema migrations. The exact commands are listed in the startup
guide; no migration SQL was run by hand.

## One-time disposable account setup

Create a disposable test account only once, through Penpot's normal
registration form. From `frontend/`, use
`node playwright/scripts/logos-auth-state.mjs register`; enter the account
details and password at its prompts. The helper does not save the password.

If email verification is pending and the native backend has no SMTP service,
inspect the exact profile first. A developer may activate only that pending,
unblocked test profile with the existing backend SREPL helper
`app.srepl.main/mark-profile-as-active!`. Do not change the password, modify
Penpot authentication code/configuration, or activate another profile. Do not
repeat registration or activation for later test runs. The P0-008B test profile
has already been registered and activated.

## Subsequent login and authenticated Chromium acceptance

The Logos native acceptance uses the existing frontend Playwright package but
has its own config. It targets the genuine Nginx app on port 3449 and does not
start the mocked frontend server on port 3000.

From a terminal on the native host, select Node 24 and capture a session by
logging in through Penpot's normal password form:

```sh
source "$HOME/.nvm/nvm.sh"
nvm use 24.22.3
cd "$HOME/Documents/Github/Logos/frontend"
node playwright/scripts/logos-auth-state.mjs login
```

The helper asks for the disposable account email and password in the terminal.
It does not echo the password. It does not store the password. After the real
Dashboard loads, Playwright writes only its authentication `storageState` to
`$HOME/.local/state/logos-penpot-native/p0-008b-browser/storage-state.json`.
The directory has mode `0700`; the file has mode `0600`. This file contains
session cookies and is a secret. Keep it outside the repository and do not
copy it into evidence or send it to another person.

Check the session and run the headed native acceptance:

```sh
source "$HOME/.nvm/nvm.sh"
nvm use 24.22.3
cd "$HOME/Documents/Github/Logos/frontend"
node playwright/scripts/logos-auth-state.mjs status
./node_modules/.bin/playwright test --config playwright/logos-native.config.js
```

The test uses a new Chromium context, so it has no cached app assets. It checks
the served JS and CSS hashes against `frontend/resources/public`, loads the
saved authenticated session, and creates a uniquely named test project and
file. It checks the Projects breadcrumb, Team ID, keyboard activation, browser
history, renaming, and Drafts. It then runs the qualified Workspace smoke for Frame,
Rectangle, Text, save/reload, and PNG export. It does not delete the test
projects. The frame tool is named “Board” in this version's English UI. R3
authenticated acceptance passed on 2026-11-21, including save/reload and PNG
export. The helper's `status` command confirms the saved session is valid.
Review the evidence and remove `P0-008B-R2-*` projects through the Dashboard
when it is safe to do so.

Screenshots, sanitized results, and Playwright output are stored under
`$HOME/.local/state/logos-penpot-native/p0-008b-browser/evidence` with
owner-only directory permissions. The test does not save traces, videos, or
authentication headers.

If `status` says the session expired or the server invalidated it, run the
`login` command again. To log out through the app and delete the local state:

```sh
source "$HOME/.nvm/nvm.sh"
nvm use 24.22.3
cd "$HOME/Documents/Github/Logos/frontend"
node playwright/scripts/logos-auth-state.mjs logout
```

To delete only the local state file, without sending a server logout, use:

```sh
source "$HOME/.nvm/nvm.sh"
nvm use 24.22.3
cd "$HOME/Documents/Github/Logos/frontend"
node playwright/scripts/logos-auth-state.mjs clear
```

The clear command does not invalidate the server session. Use `logout` when
server-side invalidation is required.

Read [startup and shutdown](LOCAL_STARTUP_AND_SHUTDOWN.md) before starting or
stopping the stack. Read [troubleshooting](TROUBLESHOOTING.md) when a service
does not pass its readiness check.

P0-007 records the current runtime, source retention choices, exporter
loopback hardening and browser regression evidence in
[`../reports/p0-007/`](../reports/p0-007/). The exporter regression test can
be focused after `pnpm run build:test`:

```sh
node target/tests/test.js --focus exporter-tests.http-test
```

## Rust research checks

Rust geometry is experimental migration research, not the product editor.
Formatting checks on both qualified crates passed without rewriting source:

```sh
cargo +1.93.0 fmt --manifest-path experimental/logos-geometry/rust/logos-geometry/Cargo.toml -- --check
cargo +1.93.0 fmt --manifest-path experimental/logos-geometry/rust/logos-geometry-wasm/Cargo.toml -- --check
```

Do not use this research workspace to add a second application or replace
Penpot geometry before compatibility and browser gates pass.
