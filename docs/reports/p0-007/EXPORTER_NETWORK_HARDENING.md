# Exporter network hardening

## Change

`exporter/src/app/http.cljs` now passes both the configured port and
`PENPOT_HTTP_SERVER_HOST` to Node's `server.listen`. Before this change, it
passed only the port, so Node listened on all interfaces while the environment
already requested `127.0.0.1`. Penpot's deployment default remains unchanged;
the native Logos startup sets the host explicitly to loopback.

## Evidence

- Focused `exporter-tests.http-test/listens-on-the-configured-host`: 1 test,
  1 assertion, 0 failures. It binds a real Node HTTP server on `127.0.0.1` and
  checks the returned socket address.
- The release build completed: 349 files, 2 compiled, 0 warnings.
- The restarted native exporter is PID 184475, cwd is the canonical checkout's
  `exporter/`, and its environment contains host `127.0.0.1`, port `6061`.
- `ss -ltnp` reports `127.0.0.1:6061`; direct `/readyz` returns HTTP 200.
- Nginx continues to listen on `127.0.0.1:3449` and proxies `/api/export` to
  `127.0.0.1:6061`.
- A real Chromium session logged in, exported the selected rectangle through
  the Workspace, and downloaded `Rectangle.zip` containing two valid PNG
  entries. This exercised the authenticated proxy/export path after restart.

The repository's `pnpm run check-fmt:clj` command could not find its `cljfmt`
executable. Running the cached formatter through Clojure found this new test
and an unchanged `renderer_svg_test.cljs` formatting issue. I formatted only
the task-owned test and a focused check of the changed source and test passes.
`clj-kondo` is not installed, so lint did not run. `PENPOT_SECRET_KEY` was
provided only to the test process and was not recorded.
