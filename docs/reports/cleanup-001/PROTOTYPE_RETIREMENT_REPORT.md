# Prototype retirement report

Prototype: `/home/navidrezadoost/Documents/Github/Logos-Native`  
Baseline: `cbc8161e5e125d13b2d65f8fba7cbd0d042799fa` on `feature/native-workspace-p0-006a`.

The source checkout was clean, had one worktree and no submodules. The listed `P0_006A_SHA256SUMS` entries verified. A complete Git bundle was created and verified; its SHA-256 is recorded in `PRESERVED_REFERENCE_EVIDENCE.md`. Seventy qualified files were copied into `experimental/logos-geometry/`; source and destination SHA-256 values match. The prototype dashboard, simplified editor and browser application were not copied.

**Retirement complete.** After PID 2417369 exited, `/proc` and `lsof` showed no process using the checkout. The only Git worktree was the target checkout. The complete bundle verified, the source checksum list passed, and all 70 source and migrated asset hashes matched. The checkout was moved to the desktop Trash; the active path is absent. Rust source and tests remain under `experimental/logos-geometry/`. Browser IndexedDB for `127.0.0.1:4174` was not inspected or changed.

Both qualified Rust crates pass `cargo +1.93.0 fmt -- --check` with rustfmt 1.8.0-stable.
