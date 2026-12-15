# Logos source of truth

## Authorized product source

- Repository: `$HOME/Documents/Github/Logos`
- Foundation: Penpot Community Edition 2.19.3
- Upstream commit: `aa12e5208136804cbf8f80870bd4f36c69bee438`
- Baseline branch: `recovery/full-penpot-logos-native`
- Runtime URL: `http://127.0.0.1:3449/`
- Policy: native builds and runtime; no Docker-based development.

The genuine Penpot Workspace is the Logos application to evolve. It owns the
document model, UI, editor tools, rendering, assets, export, authentication,
backend and persistence. This repository is currently a Penpot-derived product
baseline, not a completed rebrand or replacement implementation.

## Other local source tree

`$HOME/Documents/Github/penpot` is a source-only Penpot tree without Git
metadata. It did not serve the running Logos application and remains untouched
as reference material. It is not a second Logos product repository. Keep all
Logos development in this repository; do not remove the reference tree as part
of repository consolidation.

## Source map

| Area | Source | Role |
|---|---|---|
| Browser application | `frontend/` | Penpot Dashboard and Workspace, UI, state and browser renderer |
| Shared model and logic | `common/` | Shared Clojure/ClojureScript domain and document behavior |
| Backend | `backend/` | Clojure services, API, auth, migrations, workers and filesystem storage |
| Export service | `exporter/` | Node/ClojureScript rendering and document export |
| Renderer source | `render-wasm/` | WASM renderer build inputs; requires separately qualified EMSDK/Skia prerequisites |
| Native geometry research | `experimental/logos-geometry/` | Qualified Rust assets, fixtures and migration evidence only |
| Historical source evidence | `docs/reference-evidence/` | Checksummed source/reference packages and retired-prototype Git bundle |

## Historical boundary

`Logos-Native` and the React/IndexedDB workspace were retired. The exact old
checkout was deleted after process, worktree, backup bundle, and 70 migrated
asset hash checks passed. The bundle and migration manifest remain in
`docs/reference-evidence/prototype/` and `docs/reports/cleanup-001/`.

The separately certified reference path
`/tmp/logos-penpot-reference-p0-r1/source` is absent in this inspection. The
current product checkout still identifies as the pinned commit above. Do not
remove or recreate other historical data without verifying its owner and
provenance. Unknown databases, volumes, and user data remain protected.

## Development boundary and migration approach

All product changes belong in this repository and must extend Penpot's actual
frontend, backend, common model, exporter, and renderer as needed. Do not create
another app, editor, persistence service, or replacement workspace. Keep the
Rust migration experiment isolated until a specific Penpot behavior can move
behind a reviewed interface with parity evidence. Rust, Go and React replacement
work is future work, not baseline functionality.

Every change must preserve the current editor. Require relevant module tests,
format/lint checks, document compatibility checks where data changes, and a
real browser workflow on the native stack. A release candidate requires a
reproducible native build, login, Dashboard-to-file navigation, key tool and
panel checks, save/reopen, export, regression checks, and a review of migration
and rollback behavior.

The latest runtime and cleanup evidence is indexed in
[`docs/reports/p0-007/`](../reports/p0-007/). P0-007 fixed and verified the
native exporter loopback binding. The real editor and authenticated rectangle
export pass; text persistence after refresh and independent renderer rebuild
remain unresolved. Treat the product baseline as partial until those gates
pass.

## Cleanup classification

- `ACTIVE_PRODUCT_SOURCE`: this repository.
- `QUALIFIED_EXPERIMENTAL_ASSET`: `experimental/logos-geometry/` only.
- `REFERENCE_EVIDENCE`: `docs/reference-evidence/` and cleanup reports.
- `OBSOLETE_DUPLICATE`: retired `Logos-Native` checkout (removed); prior React
  workspace (not part of this product source).
- `UNKNOWN_DEPENDENCY`: unrelated databases, Docker resources, and caches in
  existing inventories; leave untouched until ownership is established.
