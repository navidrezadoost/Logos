# Logos baseline acceptance

Date: 2026-11-21. Repository: `Logos-Penpot-Native`. Upstream base:
`aa12e5208136804cbf8f80870bd4f36c69bee438`. Browser URL:
`http://127.0.0.1:3449/`.

## Product gate

| Gate | Result | Evidence |
|---|---|---|
| Genuine Penpot source at port 3449 | PASS | Nginx process/config/static root point to this checkout; backend classpath contains this checkout's `common` paths; frontend files and source commit verified |
| Dashboard, team, project, file, full Workspace | PASS | Real Chromium session and screenshots in `evidence/` |
| Toolbar, layers, canvas, inspector, assets/pages panels | PASS | Full Workspace screenshot after opening `New File 1` |
| Frame and rectangle editing | PASS | `Board` frame and `Rectangle` appear in the layer panel and canvas |
| Text creation, content edit, style and undo/redo | PASS | Headed Chromium created Text through the `T` shortcut and toolbar; content, bold weight, undo and redo all survived save/reload in the genuine Workspace. See `docs/reports/p0-007/TEXT_PERSISTENCE_DIAGNOSIS.md`. |
| Save and reopen | PASS | Frame and rectangle remained after reloading the file |
| PNG export | PASS | Rectangle exported from Penpot UI; output is a 140x90 RGB PNG, 297 bytes |
| Login | PASS WITH SETUP | Normal password login succeeded after a development helper locally activated the newly registered test profile |
| Email registration | BLOCKED | SMTP is unset; confirmation message was not deliverable |
| Native service readiness | PASS | Web, backend and exporter HTTP checks were 200; PostgreSQL accepted; Valkey replied `PONG` |
| Browser console/network | PARTIAL | No uncaught page errors; one HTTP 400 was recorded during login. Nginx records 400 responses for the login-with-password API from this local workflow; login later succeeded. |
| Renderer native reproducibility | PARTIAL | Existing verified files are in use; EMSDK download returned HTTP 403 |
| Exporter loopback-only binding | FAIL | Current Node exporter listens on wildcard `*:6061`; its host environment variable is ignored by the listener |

## Runtime provenance

| Process | PID at capture | cwd / command evidence |
|---|---:|---|
| PostgreSQL | 72996 | Cluster path `$HOME/.local/share/logos-penpot-native/pgdata`, `-h 127.0.0.1 -p 5433` |
| Valkey | 73007 | `$HOME/.local/opt/valkey-9.1.2/bin/valkey-server`, loopback config at 6380 |
| Nginx master | 73009 | Task-owned binary and config; loopback 3449, static root in this repo |
| Backend Java | 75052 | cwd `backend/`; Java 27; Clojure classpath includes `test:dev:src:resources:target/classes` and current checkout's `common/src`, `common/resources` |
| Exporter | 76222 | cwd `exporter/`; Node 24.22.3; `node target/app.js`; wildcard port 6061 |

PIDs are evidence from this run only. Use exact command/config/data paths when
stopping services. The backend was started with `source backend/scripts/_env`
from `backend/`, then local URI/port/storage overrides listed in
`../development/LOCAL_STARTUP_AND_SHUTDOWN.md`. The exporter was started with
the same development env file and local endpoints. Secret values are excluded.

## Persistence and renderer evidence

PostgreSQL reports migration table `migrations`, module `main`, latest step
`0158-del-forbidden-file-library-rels`; the acceptance database contains two
files. The browser reload restored both created shapes. Nginx, backend and
exporter all used task-owned runtime configuration. The filesystem asset store
is `$HOME/.local/share/logos-penpot-native/assets`.

| Artifact | SHA-256 |
|---|---|
| Frontend `index.html` | `3f410a7de38b1be67616c4c0b0a9da3b0f1c2231e358d7cc62104501174315f1` |
| Frontend `main.js` | `091d227125f5f7c35c92d3a1617347a993d88efe003f740cfd0a7921db518789` |
| Frontend `main-workspace.js` | `ea295fe541fd663f37f5df02737b378fe83f3b135731aa184dce41421aa539fe` |
| Frontend `shared.js` | `b457865ce28a23b83a75ab9cc95da7d7db500bd24242e7a72cb48214dbdaf0e0` |
| Frontend `main.css` | `7ed2bade9da1df419ccc79cae52208ac58b5e19d38982a9718051d80b9044487` |
| Exporter `target/app.js` | `d7ac85ee6a97e35bca70ff2a843fdfcca021659c17d6006634cfda02f11b8f04` |
| Frontend `render-wasm.js` | `b8fbc44391d7dab8d447a2d9bb757de060e2f1b79cced666c489585204091416` |
| Frontend `render-wasm.wasm` | `8adfa616bb82f9a7da0dc8d214f67af4ccbb603c65735a067f25b96cf714b629` |
| Exporter `render-wasm.js` | same as frontend |
| Exporter `render-wasm.wasm` | same as frontend |
| Frontend and exporter shared WASM API source | `3a2d8a4c58e0ac92a677cc4cf5c31ca5cf2db4c22023dd0b22c7bae6d8f80efc` |

Artifacts originated from previously generated, verified outputs and were
reused. This run did not reproduce the renderer from source. The certified
historical checkout path `/tmp/logos-penpot-reference-p0-r1/source` is absent;
the present Logos checkout itself remains at the exact pinned commit.

## Captured browser evidence

- `evidence/dashboard.png`
- `evidence/workspace.png`
- `evidence/workspace-after-reload.png`
- `evidence/rectangle-export.png`

The workspace images show Penpot's actual toolbar, layers/assets/pages panel,
canvas, and Design/Prototype/Inspect inspector. No account password, session
cookie, email, or browser profile data is included.

## Overall

The genuine application and initial editing/persistence/export workflow work.
This baseline remains **PARTIAL** until registration mail works, renderer
rebuilding is independently reproducible, exporter binds to loopback, and the
remaining documentation, history, and cleanup checks are complete. The app is
left running for inspection.
