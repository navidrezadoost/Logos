# Renderer reproducibility risk

The accepted frontend and exporter load the Penpot WASM renderer. These files
remain present and their paired copies match:

| File | SHA-256 |
|---|---|
| `frontend/resources/public/js/render-wasm.js` and `exporter/resources/wasm/render-wasm.js` | `b8fbc44391d7dab8d447a2d9bb757de060e2f1b79cced666c489585204091416` |
| `frontend/resources/public/js/render-wasm.wasm` and `exporter/resources/wasm/render-wasm.wasm` | `8adfa616bb82f9a7da0dc8d214f67af4ccbb603c65735a067f25b96cf714b629` |
| Shared renderer API source (frontend and exporter) | `3a2d8a4c58e0ac92a677cc4cf5c31ca5cf2db4c22023dd0b22c7bae6d8f80efc` |

These generated binaries were copied/reused from earlier verified build output.
They were not independently rebuilt during baseline acceptance. The documented
renderer command is `pnpm run build:wasm` in `frontend/`, which invokes
`../render-wasm/build frontend`. The previous attempt to fetch EMSDK returned
HTTP 403; the available native EMSDK/Skia prerequisites and a clean rebuild
have not been qualified. The exact EMSDK version and artifact-generation log
are not recoverable from the present runtime, so do not invent them.

**Risk:** a clean workstation or source rebuild may fail to recreate the
verified renderer and could break the editor or export. Preserve all four
verified copies. Do not overwrite them with a failed or unverified build.

**Next qualification:** recover the pinned renderer toolchain from trusted
source without Docker, record its version and download provenance, build both
frontend and exporter outputs from this pinned source, compare files and hashes,
then rerun the real browser editing, reload, and export workflow. Until that
passes, renderer reproducibility is unresolved and this product baseline is
partial.
