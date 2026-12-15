# Native Penpot runtime report

## Status: blocked before build

The new checkout contains the official Penpot 2.19.3 source at commit
`aa12e5208136804cbf8f80870bd4f36c69bee438`. The reference checkout remains
clean and unchanged. The recovery clone is based on the same commit; its only
untracked files are the P0-006R reports.

Static inspection confirms these source areas exist:

- `frontend/src/app/main/ui/auth/` — sign-in and other auth screens.
- `frontend/src/app/main/ui/dashboard/` — real team, project, and file UI.
- `frontend/src/app/main/ui/workspace/` and
  `frontend/src/app/main/data/workspace/` — full editor and interaction flows.
- `common/src/app/common/` — shared file, shape, change, and geometry model.
- `backend/src/app/rpc/commands/auth.clj` and
  `backend/src/app/rpc/permissions.clj` — password login and permission code.
- `render-wasm/src/` and `frontend/src/app/render_wasm/` — actual renderer and
  frontend bridge.
- `exporter/src/app/` — export service and renderer paths.

These findings prove that the source is available. They do not prove that the
application has built, started, authenticated, rendered, saved, or exported a
file in this run.

## Native preflight

At the preflight, the host reported 30 GiB RAM, about 1.8 GiB available, and
8.8 GiB swap in use with about 104 KiB free. Multiple PostgreSQL and Valkey
processes were already active. No PostgreSQL server answered on the default
local socket/port. Valkey already occupied 6379. Existing services were not
used or changed.

Node 26.10.0, Java 21, Clojure CLI 1.12.5, Rust 1.93.0, Cargo, `initdb`, and
`pg_ctl` were present. Corepack, pnpm, `emcc`, and a Valkey server executable
were absent from PATH. The Penpot frontend pins pnpm 12.16.1. Ports 4174 and
4175 were free.

No dependencies were installed, no PostgreSQL/Valkey cluster was started, and
no Penpot build or browser was launched. The available RAM and exhausted swap
do not leave a safe margin for the frontend compiler, renderer build, backend,
database, and browser acceptance run together. This follows the brief's
preflight rule; no container fallback was used.

## Next R0 run

After memory and isolated services are available, use this checkout to install
the pinned native frontend dependencies, build the renderer and full frontend,
start the backend against a task-owned PostgreSQL cluster and Valkey instance,
and serve the actual Penpot frontend on loopback port 4175. Verify all asset
loads and complete the real login-to-export workflow before any branding edit.

The exact command sequence remains unverified and belongs in
`NATIVE_LOGOS_LOCAL_RUNBOOK.md` after it passes end to end.
