# Repository migration report

## Destination

P0-006A created the persistent repository at
`$HOME/Documents/Github/Logos-Native`. The task destination did not exist
before the work, so no existing Logos repository or worktree was overwritten.
The repository is on `feature/native-workspace-p0-006a` and has no remote.
The P0-005 source tree at `/tmp/logos-native-migration` was left in place.

## Imported source

The migration began with the qualified P0-005 Rust geometry crate, Rust/WASM
adapter, and React geometry playground. The original 40-file source manifest
and file hashes are retained in `SOURCE_PROVENANCE_MANIFEST.json`. At import,
all 40 manifest entries were verified byte-for-byte against the source tree.
The existing Rust geometry core remains byte-identical. The workspace then
moved the typed geometry client into `packages/geometry-client`, removed
generated WASM bindings and build outputs from source control, and updated the
playground to use that shared package. The adapter gained the additive
`rect_rotation_transform` call needed by the document contract; its tests pass.
The original P0-003/004 matrix and geometry suites still pass 20/20 and 52/52.

Generated bindings, `target`, `node_modules`, `dist`, browser profiles, and
dependency caches are not included in Git. Source notices and the MPL-2.0
license are retained.

## Toolchain and reference

The workspace pins Node 26.10.0, pnpm 10.28.2, Rust 1.93.0, the WASM target,
and wasm-bindgen 0.2.126. This machine had Rust 1.93.0 installed as the
`stable` toolchain alias; it did not have the exact Rustup alias installed.
All Rust checks passed with `RUSTUP_TOOLCHAIN=stable`, whose compiler reported
version 1.93.0. The repository pin remains exact and Rustup can install it on
another machine. No system toolchain setting was changed.

The protected Penpot checkout remains at
`aa12e5208136804cbf8f80870bd4f36c69bee438` and has a clean Git status. No
container commands or Docker services were used. No protected Logos database,
worktree, remote, or branch was changed.

## Verification

The frozen pnpm install, both Rust format checks and test suites, both live
Penpot differential suites, production build, four geometry-playground
Playwright tests, and 13 application browser-acceptance checks passed. Raw
logs and sanitized browser evidence are in
`docs/reports/p0-006a-evidence/`.
