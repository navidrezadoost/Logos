# Canonical runtime identity

Status: verified on 2026-11-21. The process remained available throughout the
audit. No secrets are recorded here.

## Repository and process identity

| Component | Observed identity |
|---|---|
| Product checkout | `$HOME/Documents/Github/Logos-Penpot-Native` |
| Git branch and HEAD | `recovery/full-penpot-logos-native`, `3fea2e13239a3df5d21e4ed61f6f978886c8d572` |
| Pinned Penpot source | `aa12e5208136804cbf8f80870bd4f36c69bee438` |
| Frontend | Nginx serves this checkout's `frontend/resources/public` at `127.0.0.1:3449`; `/` returned HTTP 200 |
| Backend | Java 27 / Clojure CLI 1.12.5.1664, PID 75052, `backend/` cwd, classpath includes this checkout's `common/src` and resources, bound at `127.0.0.1:6060` |
| Exporter | Node 24.22.3, PID 184475, `exporter/` cwd, `target/app.js`, configured host `127.0.0.1`, port 6061 |
| Nginx | 1.30.5, task-owned config under `$HOME/.local/state/logos-penpot-native/nginx/`, static root is this checkout, bound at `127.0.0.1:3449` |
| PostgreSQL | 18.6, PID 72996, task-owned data under `$HOME/.local/share/logos-penpot-native/pgdata`, `127.0.0.1:5433`, database `penpot` |
| Valkey | 9.1.2, PID 73007, task-owned config under `$HOME/.local/state/logos-penpot-native/valkey/`, `127.0.0.1:6380` |

The Nginx document root, backend classpath, exporter cwd, and process commands
all resolve to the canonical checkout. The retired React/IndexedDB prototype
is absent; no active product process serves port 4174. Nginx and database/cache
health probes passed. The exporter direct `/readyz` probe returned HTTP 200.
The application remains the genuine Penpot dashboard and Workspace.

Renderer artifact hashes and the unresolved clean-build provenance are in
[`NATIVE_RENDERER_REPRODUCIBILITY.md`](NATIVE_RENDERER_REPRODUCIBILITY.md).
