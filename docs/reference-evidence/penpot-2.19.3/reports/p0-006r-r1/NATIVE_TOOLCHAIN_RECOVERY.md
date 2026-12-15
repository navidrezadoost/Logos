# Native toolchain recovery — P0-006R-R1

Checked 2026-11-20. No package installation or system tool upgrade was done.

| Tool | Result |
|---|---|
| Node | `v26.10.0`, present. |
| pnpm | Source pins `pnpm@12.16.1` with integrity. `npm exec --offline --yes --package=pnpm@12.16.1 -- pnpm --version` returned `12.16.1` from the local npm cache. No network install was needed. |
| Corepack | PATH has no Corepack shim; its cache only contained pnpm 10.28.2. The exact pinned pnpm tarball was already in npm's cache. |
| Project dependencies | No root or frontend `node_modules` directory in this recovery checkout. Dependencies were not installed. |
| PostgreSQL | `/usr/bin` provides PostgreSQL 18.6 `initdb`, `pg_ctl`, `psql`, `pg_isready`, and `postgres`. No database was initialized or started. |
| Valkey/Redis | No `valkey-server` or `redis-server` found in PATH or checked native binary locations. Existing port 6379 is occupied and was not probed for reuse or changed. |
| Rust | `rustc 1.93.0`; targets `wasm32-unknown-emscripten`, `wasm32-unknown-unknown`, and host target are installed. |
| Emscripten | `emcc` and `/opt/emsdk/emsdk_env.sh` were not present. No compatible renderer `.wasm`/JS output was found in the recovery checkout. |
| Java / Clojure | Java 21 and Clojure CLI 1.12.5 were present in the R0 preflight. Existing Java compiler processes consume substantial RAM. |
| Browser | Firefox 159.0.1 and Google Chrome 133.0.6943.126 are installed (`/opt/google/chrome/chrome`). No browser was launched for acceptance. |

The renderer README and scripts require the `wasm32-unknown-emscripten`
target, Emscripten and a matching Penpot Skia binaries archive. The pinned
build script expects `/opt/emsdk/emsdk_env.sh` and names the Skia artifact
version/hash. Rust target availability alone does not satisfy those needs.
No unrelated `.wasm` asset was treated as a renderer substitute.

`pnpm` is recovered for later commands, but installing workspace dependencies
would add load while the host has 328 KiB free swap and active memory PSI.
No install, build, or global toolchain update was attempted.
