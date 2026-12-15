# R1 environment manifest

## Workspace and source

- R1 root: `/tmp/logos-penpot-reference-p0-r1`
- Official source: `/tmp/logos-penpot-reference-p0-r1/source`
- Source tag/commit: `2.19.3` / `aa12e5208136804cbf8f80870bd4f36c69bee438`
- Source Git status after build and verification: clean.
- Previous P0 source and Logos resources: not used as inputs and not modified by this run.

## Host and tools

- Host OS: Linux x86_64, kernel 6.12.112-1.
- CPU/RAM: 24 CPUs / 30 GiB RAM.
- Docker Engine: 29.8.2.
- Docker Compose plugin was unavailable; standalone docker-compose 5.6.0 was used.
- Browser test image: `mcr.microsoft.com/playwright:v1.63.0-noble`, image ID `sha256:2c1f4e0fd6450f43ddb46d60c2a6df30855a8588e165b1f2559fb0eda8d7ff35`; Playwright 1.63.0 / Chromium 153.0.8010.12.
- Devenv image: `penpotapp/devenv@sha256:47f60262ec3a3098347eddb7308cf17fe7b4ab53e85cb911693843881b7b3013`.
- Container toolchain observed: Node 24.22.3; project-managed pnpm 12.16.1 (image pnpm 12.21.0); Rust/Cargo 1.91.0; OpenJDK 27.0.1.1; Clojure 1.12.5.1664; Emscripten 4.0.6. `rust-toolchain.toml` selects Rust 1.91.0 for render-wasm.

## Isolated services

- Compose project: `logos-penpot-reference-p0-r1`.
- Network: `logos-penpot-reference-p0-r1-net`, `172.19.0.0/16`, gateway `172.19.0.1`.
- Dedicated volumes: `logos-penpot-reference-p0-r1-postgres`, `...-valkey`, `...-rustfs`, `...-mailpit`, `...-user-data`.
- Services: main, PostgreSQL 18.6, Valkey 8.1.10, RustFS 1.0.3, Mailpit 1.32, test-openldap 2.1.
- Host application ports bind to loopback. App HTTPS is `127.0.0.1:13459` to container 3449; host port 3449 has a task-local loopback relay to the same container port for generated export URLs. HTTP is 13460; Storybook is 13461; MCP ports are 14411/14413. Other task ports are listed in `runtime/defaults.env` and `runtime/compose.*.yml`.
- Infra image digests are pinned in `runtime/compose.infra.yml`: RustFS `sha256:9ca9559533b537d10482fe923288b676ad08f92a7069d9a17327fbae3cab688b`, PostgreSQL `sha256:e3d24f6906d0760bf4da0dae872415391ededefad23fd471c47dc53b0ddf3c42`, Valkey `sha256:640c5e62cea04b6d6f2084232651d0cc70362d31f4f805e7be94dbed6855e8f2`, Mailpit `sha256:0790692be935ea4420d085694f7985b1f692ca6a8771ab0e0bd8ba75ac180498`, LDAP `sha256:133952e806f6e88af4a7a24dc5714e27cdddb41fceeff5ff4f384ae1d836db26`.
- PostgreSQL, Valkey, and object storage are R1-only. No R0 or Logos database volume was mounted.

## Task-local files

- Runtime Compose and env: `runtime/compose.infra.yml`, `runtime/compose.main.yml`, `runtime/defaults.env`.
- Browser scripts and test session: `runtime/browser/`.
- Disposable account credentials: `runtime/test-account.env` (mode 0600). They are not copied into reports or logs.
- The only source-tree runtime override is ignored `source/backend/scripts/_env.local`; it sets the Admin Console URI blank. The source Git status remains clean.
- Evidence and reports: `evidence/` and `docs/rebaseline/`.
