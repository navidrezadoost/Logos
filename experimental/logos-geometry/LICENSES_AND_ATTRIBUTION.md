# Licenses and attribution

## Logos source

The imported P0-003/004 `logos-geometry` crate declares MPL-2.0 in its Cargo
manifest. The imported P0-005 geometry WASM adapter is derived from that crate
and retains its MPL-2.0 dependency/license declaration. This repository ships
the Mozilla Public License 2.0 in `LICENSE`.

The Penpot reference is pinned to version 2.19.3, commit
`aa12e5208136804cbf8f80870bd4f36c69bee438`. Reference code remains in its
separate protected checkout. This repository includes only the P0-002B
contract, selected fixtures, compatibility notes, and generated numeric test
inputs/reports needed to explain the source-derived behavior. Those materials
are attributed to the pinned Penpot project; see `docs/reference/p0-002b/` and
`docs/reports/GEOMETRY_FIXTURE_PROVENANCE.md`.

## Third-party packages

The exact package versions are recorded in `pnpm-lock.yaml`.

- React and React DOM 19.3.1 — MIT, Meta Platforms, Inc.
- React Router DOM 7.18.6 — MIT, Remix Software, Inc.
- Vite 8.3.8 and `@vitejs/plugin-react` 6.3.0 — MIT.
- TypeScript 5.9.3 — Apache-2.0, Microsoft Corporation.
- Playwright / `@playwright/test` 1.64.1 — Apache-2.0, Microsoft Corporation.
- pnpm 10.28.2 — MIT, pnpm contributors.
- wasm-bindgen 0.2.126 — MIT OR Apache-2.0, wasm-bindgen contributors.

Rust compiler toolchain components retain their upstream Rust licenses. This
summary is not a substitute for the license files distributed with package
artifacts; dependency package notices are available from the pinned package
registry metadata and Cargo crates.
