# Native troubleshooting

## Memory pressure or stale watchers

Check `free -h`, `/proc/pressure/memory`, and process owners before starting
builds. This run had about 19 GiB available, no swap in use, and zero memory
PSI averages. Inspect exact process arguments and cwd before stopping a stale
watch JVM. Never terminate a user-owned VS Code, browser, or unrelated process.

## PostgreSQL does not accept connections

```sh
pg_isready -h 127.0.0.1 -p 5433 -d penpot
ss -ltnp
tail -n 60 "$HOME/.local/state/logos-penpot-native/postgres.log"
```

Use the task-owned cluster at
`$HOME/.local/share/logos-penpot-native/pgdata`. Do not run `initdb` over that
path or change shared database services. The accepted database was PostgreSQL
18.6, database `penpot`, role `penpot`, with main migration step
`0158-del-forbidden-file-library-rels`.

## Valkey does not respond

```sh
"$HOME/.local/opt/valkey-9.1.2/bin/valkey-cli" \
  -h 127.0.0.1 -p 6380 ping
ss -ltnp
tail -n 60 "$HOME/.local/state/logos-penpot-native/valkey/valkey.log"
```

Expected reply: `PONG`. The task config binds `127.0.0.1:6380` and disables
persistence because it is a local cache. Do not connect the backend to port
6379 by accident; unrelated Valkey processes may already use that port.

## Missing frontend files

Check that Nginx root resolves to this checkout's
`frontend/resources/public`, and that `index.html` exists. Rebuild the frontend
with the commands in the [native guide](NATIVE_DEVELOPMENT_GUIDE.md), then
restart only the task-owned Nginx process if config or static serving changed.
Nginx's own cwd is not sufficient evidence of which files it serves; inspect
the `root` directive.

## Renderer/WASM missing or changed

Check both frontend and exporter WASM files and compare their hashes in
`../architecture/NATIVE_RUNTIME_ARCHITECTURE.md`. Do not delete or overwrite the
last verified artifacts. `pnpm run build:wasm` may fail when EMSDK download
returns HTTP 403; that failure is known and does not prove native rebuild
reproducibility. See [renderer risk](../reports/RENDERER_REPRODUCIBILITY_RISK.md).

## pnpm cannot resolve offline

Activate NVM Node 24.22.3, then check `pnpm --version`; expected 12.16.1. Use
`pnpm install --frozen-lockfile` from `frontend/` or `exporter/`. Do not update
lockfiles to work around a missing cache, and do not substitute system Node 26
for this accepted runtime.

## Exporter fails

Check exporter `/readyz` on 6061 and backend `/readyz` on 6060, then inspect the
foreground exporter logs. Nginx forwards `/api/export` to 6061. A failed
browser export can also reflect a missing Playwright Chromium build. The
accepted PNG export used Chromium for Testing 156.0.8078.4 from the task-owned
browser cache.

## Browser login and registration

Open the loopback URL and use an account configured for this local Penpot
instance. SMTP is not configured in the accepted run; registration therefore
shows an email confirmation screen but cannot send a message. The acceptance
profile was activated by a local development-only backend helper, then signed
in with the normal password UI. Do not reuse or publish that test account's
credentials. For a fresh registration test, configure a task-owned mail sink
or SMTP service through Penpot's documented settings and verify delivery.

## Service endpoints

```sh
curl -fsS http://127.0.0.1:3449/ >/dev/null
curl -fsS http://127.0.0.1:6060/readyz
curl -fsS http://127.0.0.1:6061/readyz
pg_isready -h 127.0.0.1 -p 5433 -d penpot
"$HOME/.local/opt/valkey-9.1.2/bin/valkey-cli" -h 127.0.0.1 -p 6380 ping
```
