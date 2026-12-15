# Native renderer reproducibility

The frontend and exporter use matching renderer outputs:

| Artifact | SHA-256 |
|---|---|
| `render-wasm.js` (frontend and exporter) | `b8fbc44391d7dab8d447a2d9bb757de060e2f1b79cced666c489585204091416` |
| `render-wasm.wasm` (frontend and exporter) | `8adfa616bb82f9a7da0dc8d214f67af4ccbb603c65735a067f25b96cf714b629` |
| shared renderer API source | `3a2d8a4c58e0ac92a677cc4cf5c31ca5cf2db4c22023dd0b22c7bae6d8f80efc` |

These outputs came from the previously verified build and remain in place.
P0-007 rebuilt only the exporter application; it did not rebuild or overwrite
renderer files. The editor and exporter runtime continue to load these hashes.

The exact Emscripten SDK version, compiler identity and reproducible native
build transcript remain unknown. The prior SDK retrieval returned HTTP 403.
No unverified binary was downloaded or substituted. Rebuild with the pinned
`render-wasm/build` and frontend/exporter build scripts only after obtaining a
trusted, compatible Emscripten and Skia toolchain. Compare both output pairs by
SHA-256, then rerun browser editing, save/reopen and export. Keep a copy of the
four verified outputs before that qualification attempt.

Status: runtime compatible; independent clean rebuild not qualified.
