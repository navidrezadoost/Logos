# Local startup and shutdown

This procedure records the accepted native command sequence. It starts only
the task-owned Logos services. It does not start Docker or a frontend server.
The live stack was started on 2026-11-21. Its source checkout moved to
`$HOME/Documents/Github/Logos` on 2026-11-23; the services remain running.

Set a path for the native binary and data roots:

```sh
export LOGOS_REPO="$HOME/Documents/Github/Logos"
export LOGOS_STATE="$HOME/.local/state/logos-penpot-native"
export LOGOS_DATA="$HOME/.local/share/logos-penpot-native"
```

## Start services

1. Start the existing task-owned PostgreSQL cluster:

   ```sh
   pg_ctl -D "$LOGOS_DATA/pgdata" \
     -l "$LOGOS_STATE/postgres.log" \
     -o '-h 127.0.0.1 -p 5433' start
   pg_isready -h 127.0.0.1 -p 5433 -d penpot
   ```

2. Start Valkey with its loopback-only config (the config has `daemonize yes`):

   ```sh
   "$HOME/.local/opt/valkey-9.1.2/bin/valkey-server" \
     "$LOGOS_STATE/valkey/valkey.conf"
   "$HOME/.local/opt/valkey-9.1.2/bin/valkey-cli" \
     -h 127.0.0.1 -p 6380 ping
   ```

3. Start the backend in a terminal from the repository. These are the
   overrides used by the accepted run; `scripts/_env` loads development
   defaults. Never print or commit the environment values from that file.

   ```sh
   cd "$LOGOS_REPO/backend"
   source ./scripts/_env
   export PENPOT_HTTP_SERVER_HOST=127.0.0.1
   export PENPOT_HTTP_SERVER_PORT=6060
   export PENPOT_PUBLIC_URI=http://127.0.0.1:3449
   export PENPOT_DATABASE_URI=postgresql://127.0.0.1:5433/penpot
   export PENPOT_DATABASE_USERNAME=penpot
   export PENPOT_DATABASE_PASSWORD=
   export PENPOT_REDIS_URI=redis://127.0.0.1:6380/0
   export PENPOT_OBJECTS_STORAGE_BACKEND=fs
   export PENPOT_OBJECTS_STORAGE_FS_DIRECTORY="$LOGOS_DATA/assets"
   export JAVA_HOME=/usr/lib/jvm/java-27-openjdk
   export PATH="$JAVA_HOME/bin:$PATH"
   export PENPOT_FLAGS="$PENPOT_FLAGS disable-admin-console"
   clojure -A:dev -M -m app.main
   ```

4. Start the exporter in another terminal. The accepted run used NVM Node
   24.22.3. `scripts/_env` is sourced for the shared key, but keep all values
   private.

   ```sh
   cd "$LOGOS_REPO/exporter"
   source ../backend/scripts/_env
   source "$HOME/.nvm/nvm.sh"
   nvm use 24.22.3
   export PENPOT_PUBLIC_URI=http://127.0.0.1:3449
   export PENPOT_INTERNAL_URI=http://127.0.0.1:3449
   export PENPOT_HTTP_SERVER_HOST=127.0.0.1
   export PENPOT_HTTP_SERVER_PORT=6061
   export PENPOT_REDIS_URI=redis://127.0.0.1:6380/0
   export PLAYWRIGHT_BROWSERS_PATH="$LOGOS_STATE/playwright-browsers"
   node target/app.js
   ```

   The exporter binds to the configured host. For this native stack, keep it
   at `127.0.0.1`; do not set a wildcard host. The startup regression in
   `docs/reports/p0-007/EXPORTER_NETWORK_HARDENING.md` records the listener
   check.

5. The accepted frontend build output already exists in
   `frontend/resources/public`. Start Nginx from any directory:

   ```sh
   "$HOME/.local/opt/nginx-1.30.5/sbin/nginx" \
     -p "$LOGOS_STATE/nginx/" \
     -c "$LOGOS_STATE/nginx/nginx.conf"
   ```

6. Open <http://127.0.0.1:3449/>. The Nginx config serves the real Penpot
   frontend, proxies API/assets/websocket requests to 6060, and export requests
   to 6061.

The readiness evidence for this run was HTTP 200 from `/`, backend `/readyz`,
and exporter `/readyz`, plus PostgreSQL accepting connections and Valkey
returning `PONG`. The actual browser workflow is recorded in
`../reports/LOGOS_BASELINE_ACCEPTANCE.md`.

## Stop only these task-owned services

Do not stop the shared host's other PostgreSQL, cache, Nginx or browser
processes. Stop the backend and exporter with Ctrl-C in the terminals where
their foreground commands run. For the detached services, use their exact
task-owned configs/data paths:

```sh
"$HOME/.local/opt/nginx-1.30.5/sbin/nginx" \
  -p "$LOGOS_STATE/nginx/" -c "$LOGOS_STATE/nginx/nginx.conf" -s quit
"$HOME/.local/opt/valkey-9.1.2/bin/valkey-cli" \
  -h 127.0.0.1 -p 6380 shutdown nosave
pg_ctl -D "$LOGOS_DATA/pgdata" stop -m fast
```

Check that only the expected listeners are gone. Do not use `pkill`, broad
process-name matching, Docker commands, `docker compose down`, or data deletion.
The safe stop sequence is documented but was not executed in this acceptance
because the verified application was intentionally left running.
