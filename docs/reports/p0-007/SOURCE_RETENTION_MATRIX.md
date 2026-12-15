# Source retention matrix

| Area | Class | Retention rule |
|---|---|---|
| `frontend/` and `frontend/resources/` | `ACTIVE_PRODUCT` / `BUILD_DEPENDENCY` | Keep the full Penpot UI, dynamic assets and generated files required by the existing build. |
| `backend/` and migrations | `ACTIVE_PRODUCT` / `BUILD_DEPENDENCY` | Keep auth, permissions, RPC, persistence, compatibility and migration history. |
| `common/` | `ACTIVE_PRODUCT` / `TEST_DEPENDENCY` | Keep shared schemas, document rules and geometry used across language boundaries. |
| `exporter/` | `ACTIVE_PRODUCT` / `TEST_DEPENDENCY` | Keep authenticated export routes, browser pool, WASM consumers and tests. |
| `render-wasm/` and paired outputs | `BUILD_DEPENDENCY` / `ACTIVE_PRODUCT` | Preserve source and current matching outputs until exact native regeneration is qualified. |
| `experimental/logos-geometry/` | `QUALIFIED_EXPERIMENTAL` / `HISTORICAL_REFERENCE` | Preserve as isolated Rust migration research; do not treat it as an editor or runtime replacement. |
| `docs/reference-evidence/` | `HISTORICAL_REFERENCE` | Preserve provenance, prior source backup, evidence and migration manifests. |
| Remaining legacy containers, databases, images and volumes | `UNKNOWN` | Leave untouched unless owner, dependencies and safe removal are independently proven. |

No row is classified `OBSOLETE_VERIFIED` for a path in the current checkout.
