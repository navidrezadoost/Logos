# Source dependency inventory

Status: reviewed at subsystem level on 2026-11-21. No source deletion was
justified by this audit.

## Dependency graph

```mermaid
flowchart LR
  F[frontend ClojureScript and assets] --> C[common CLJC contracts and algorithms]
  B[backend Clojure services and migrations] --> C
  B --> DB[(PostgreSQL)]
  B --> V[(Valkey)]
  E[exporter ClojureScript and Node] --> C
  E --> B
  E --> V
  F --> R[render-wasm source and generated runtime]
  E --> R
  N[Nginx native proxy] --> F
  N --> B
  N --> E
  X[experimental/logos-geometry] -. qualified research only .-> C
  D[docs and reference evidence] -. provenance and operations .-> F
```

## Retained subsystems

| Subsystem | Classification | Why it stays |
|---|---|---|
| `frontend/` including `resources/` | `ACTIVE_PRODUCT`, `BUILD_DEPENDENCY` | Genuine Dashboard, Workspace, tool panels, rendering clients, static build and generated runtime assets |
| `backend/` | `ACTIVE_PRODUCT`, `BUILD_DEPENDENCY` | Authentication, RPC authorization, file/project/team operations, migrations, persistence and export support |
| `common/` | `ACTIVE_PRODUCT`, `BUILD_DEPENDENCY`, `TEST_DEPENDENCY` | Shared schemas, document contract, geometry and code imported by frontend, backend and exporter |
| `exporter/` | `ACTIVE_PRODUCT`, `BUILD_DEPENDENCY`, `TEST_DEPENDENCY` | Authenticated image/vector/document exports and Node-side renderer integration |
| `render-wasm/` | `BUILD_DEPENDENCY`, `TEST_DEPENDENCY` | Source and build scripts for the paired frontend/exporter renderer; exact native rebuild is not yet qualified |
| `experimental/logos-geometry/` | `QUALIFIED_EXPERIMENTAL`, `HISTORICAL_REFERENCE` | 70 migrated, hash-verified Rust files and compatibility evidence; not in the active application graph |
| `docs/` | `HISTORICAL_REFERENCE`, operational dependency | Product provenance, accepted runtime evidence, source contracts and recovery instructions |
| Fonts, icons, templates, migrations and vendored assets | `ACTIVE_PRODUCT` or `BUILD_DEPENDENCY` | Dynamically resolved or data-driven; absence from a direct entry-point import does not prove they are unused |

The checkout has 2,683 tracked frontend files, 567 backend, 332 common, 238
renderer, 56 exporter, 73 experimental, 25 scripts and 962 docs files. There is
no root-level `resources/` directory; product assets are in module resource
trees. This inventory is architectural, not a file-by-file static reachability
claim.
