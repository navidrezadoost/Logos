# Native runtime architecture

The accepted development stack is a set of native processes backed by task-owned
local state under `$HOME/.local`. The browser uses one loopback Nginx origin.

```mermaid
flowchart LR
  Browser -->|127.0.0.1:3449| Nginx
  Nginx -->|static files| Frontend
  Nginx -->|/api, /assets, websocket| Backend
  Nginx -->|/api/export| Exporter
  Backend -->|5433| PostgreSQL
  Backend -->|6380| Valkey
  Backend -->|filesystem| Assets
  Exporter -->|6060/internal assets| Backend
  Exporter -->|6380| Valkey
```

| Service | Verified build | Bind | Source/state |
|---|---|---|---|
| Nginx | 1.30.5 | `127.0.0.1:3449` | Binary and config in `$HOME/.local`; static root is this repo's `frontend/resources/public` |
| Penpot backend | Java 27, Clojure CLI 1.12.5.1664 | `127.0.0.1:6060` | `backend/`, `common/src`, `common/resources`; `-A:dev -M -m app.main` |
| Exporter | Node 24.22.3; package lock selects Playwright 1.62.1 | `127.0.0.1:6061` | `exporter/target/app.js`; `app.http/init` now passes the configured host to `listen` |
| PostgreSQL | 18.6 | `127.0.0.1:5433` | `$HOME/.local/share/logos-penpot-native/pgdata`; database `penpot` |
| Valkey | 9.1.2 | `127.0.0.1:6380` | Task-owned config/data under `$HOME/.local/state/logos-penpot-native/valkey/` |
| Frontend | Penpot ClojureScript/shadow-cljs build | Nginx static files | No separate frontend server process in this accepted run |

Nginx's process working directory resolves to the `penpot` checkout, but the
process command points to the task-owned Nginx config and that config's static
root points to this Logos repository. Source provenance is established from
the command, classpath, config, file root, pinned Git commit and hashes, not
from Nginx's cwd alone. The Java process cwd is `backend/`; its live classpath
includes `common/src` and `common/resources` from the same checkout. Exporter
cwd is `exporter/`.

Nginx, PostgreSQL, Valkey, and the native exporter bind only loopback. Exporter
`app.http/init` uses `PENPOT_HTTP_SERVER_HOST` and
`PENPOT_HTTP_SERVER_PORT`; the native run sets these to `127.0.0.1` and `6061`.
The regression test binds a real Node server to the configured loopback host.
Nginx proxies export requests to `127.0.0.1:6061`.

Backend filesystem assets are stored at
`$HOME/.local/share/logos-penpot-native/assets`. Nginx's internal asset alias
uses that directory. PostgreSQL migration table `migrations` reported module
`main`, latest step `0158-del-forbidden-file-library-rels`, timestamp
`2026-11-20 19:50:09.863084`; database `file` table contains two files from
the acceptance dataset.

## Frontend and exporter build artifact hashes

The following generated outputs were present during acceptance. They are
ignored build outputs and are not checked into Git. Rebuild commands are in the
[native development guide](../development/NATIVE_DEVELOPMENT_GUIDE.md).

| Artifact | SHA-256 |
|---|---|
| `frontend/resources/public/index.html` | `3f410a7de38b1be67616c4c0b0a9da3b0f1c2231e358d7cc62104501174315f1` |
| `frontend/resources/public/css/main.css` | `7ed2bade9da1df419ccc79cae52208ac58b5e19d38982a9718051d80b9044487` |
| `frontend/resources/public/js/main.js` | `091d227125f5f7c35c92d3a1617347a993d88efe003f740cfd0a7921db518789` |
| `frontend/resources/public/js/main-workspace.js` | `ea295fe541fd663f37f5df02737b378fe83f3b135731aa184dce41421aa539fe` |
| `frontend/resources/public/js/shared.js` | `b457865ce28a23b83a75ab9cc95da7d7db500bd24242e7a72cb48214dbdaf0e0` |
| `frontend/resources/public/js/render.js` | `2643b65cb6e1fd4aece889a43ab35b4688eec517685decfc7b4f30c0cefa1745` |
| `exporter/target/app.js` | `d7ac85ee6a97e35bca70ff2a843fdfcca021659c17d6006634cfda02f11b8f04` |

## Renderer provenance

Frontend and exporter copies of `render-wasm.js` have SHA-256
`b8fbc44391d7dab8d447a2d9bb757de060e2f1b79cced666c489585204091416`; copies
of `render-wasm.wasm` have SHA-256
`8adfa616bb82f9a7da0dc8d214f67af4ccbb603c65735a067f25b96cf714b629`.
The shared WASM API source hash is
`3a2d8a4c58e0ac92a677cc4cf5c31ca5cf2db4c22023dd0b22c7bae6d8f80efc` in both
frontend and exporter source trees. The binary artifacts were reused from the
previous verified output; they were not independently rebuilt in this run.
See [renderer reproducibility risk](../reports/RENDERER_REPRODUCIBILITY_RISK.md).
