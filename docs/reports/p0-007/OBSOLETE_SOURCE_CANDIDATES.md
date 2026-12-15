# Obsolete source candidates

Status: no current source path met the evidence threshold for deletion.

| Candidate | Classification | Evidence and disposition |
|---|---|---|
| `Logos-Native/` prototype checkout | `OBSOLETE_VERIFIED`, already retired before P0-007 | The exact checkout is absent, the active Git worktree list contains only `Logos-Penpot-Native`, and the bundle plus 70 destination hashes against recorded source hashes verify. P0-007 removed no path. |
| React/IndexedDB prototype build | `OBSOLETE_VERIFIED` as an active product, not as historical evidence | No active product process serves its former port 4174. Historical migration records stay under `docs/`; browser IndexedDB was not inspected or deleted. |
| `experimental/logos-geometry/` | `QUALIFIED_EXPERIMENTAL`, not obsolete | Contains the 70-file migrated geometry work, Rust tests, WASM adapter, differential fixtures and provenance. No active app import was found or expected. Retain it outside runtime. |
| Generated renderer JS/WASM | `ACTIVE_PRODUCT` runtime artifacts; source rebuild risk is separate | Frontend and exporter copies match recorded SHA-256 values and are required by render/export paths. Do not remove or replace them until a qualified rebuild succeeds. |
| Unused-looking Penpot modules, assets, fonts and migrations | `UNKNOWN` without narrower dynamic dependency proof | Penpot uses runtime namespace resolution, generated assets, document migrations and cross-module contracts. No age- or import-only deletion was accepted. |

Paths removed in this task: none. This is the safe result of the cleanup gate;
the accepted baseline remains reversible through Git.
