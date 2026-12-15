# Native local runbook — P0-006R-R1

This is a blocked-runbook outline; it does not claim a working runtime.

## Before resuming

1. Ask the owner of the existing Penpot development session to stop any
   unneeded watch/compiler process from its own terminal.
2. Recheck RAM, swap, PSI, and `vmstat`; record the result. Do not run
   `swapoff` or change system swap settings.
3. Provide a native Valkey/Redis-compatible server on a task-owned port and
   the exact pinned Emscripten/Skia toolchain, or a provenance-verified output
   from this exact source revision.
4. Confirm ports 5433, 6380, and 4175 are free. Do not use 6379.

## Tool checks

```sh
cd "$HOME/Documents/Github/Logos-Penpot-Native"
git rev-parse HEAD
npm exec --offline --yes --package=pnpm@12.16.1 -- pnpm --version
pg_config --version
rustc --version
test -f /opt/emsdk/emsdk_env.sh
```

The pinned revision is `aa12e5208136804cbf8f80870bd4f36c69bee438`.
The final `test` currently fails because Emscripten is absent. Do not run the
frontend install/build until resource checks pass.

## Startup and acceptance

Create a new task-owned PostgreSQL cluster and cache data directory; bind both
services to loopback on 5433 and 6380. Use unique credentials and log files.
Start PostgreSQL, verify readiness and migrations, then start the cache and
verify its protocol. Start the Penpot backend, then build and serve the genuine
frontend at `http://127.0.0.1:4175/`. Record process IDs, command lines, logs,
source revision, and memory after each step. Do not start another component
until the current one is healthy.

In Firefox or Chromium, capture the full workflow: registration/login,
dashboard, project, design file, frame, rectangle, text, edit, save, refresh,
and reopen. Capture screenshots, console messages, network failures, backend
logs, and database persistence evidence. Test export only after its required
infrastructure is ready. Keep the services running after successful
qualification for manual inspection.
