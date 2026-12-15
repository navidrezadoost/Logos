# Obsolete source cleanup

The only obsolete active checkout targeted in this baseline was
`$HOME/Documents/Github/Logos-Native`. It was deleted after checking that PID
2417369 had exited, no process cwd or open file handle remained, and the
checkout had one Git worktree. The operation removed only the confirmed exact
Trash copy; it did not empty Trash or inspect/delete IndexedDB.

Before removal:

- Git HEAD matched `cbc8161e5e125d13b2d65f8fba7cbd0d042799fa`.
- The full Git history bundle was verified:
  `docs/reference-evidence/prototype/Logos-Native-cbc8161.bundle`.
- Bundle SHA-256:
  `2328fb9c6eab3c1abdd7594d69e49ffe1407b9a05475d1d9cfeeaf04794670f1`.
- All 70 migrated Rust source/test assets matched the migration manifest's
  source and destination SHA-256 values.
- Rust source, tests, fixtures and attribution remain in
  `experimental/logos-geometry/`.

The prototype UI and React/IndexedDB implementation were not copied into this
product repository. The original checkout is absent. Two qualified Rust crate
format checks pass with Rust 1.93.0/rustfmt 1.8.0-stable and changed no files.

Reference source evidence remains under `docs/reference-evidence/`. The
separately recorded certified checkout at
`/tmp/logos-penpot-reference-p0-r1/source` is now absent. Do not claim it was
removed by this task; its current absence is an unresolved provenance and
reproducibility risk. The actual Logos source remains at the pinned upstream
commit and was not modified by cleanup.

Unrelated databases, PostgreSQL volumes, Valkey containers, Docker images,
networks, and caches were not changed. Existing resource inventories remain in
`docs/reports/cleanup-001/`; uncertain ownership is a reason to preserve them.
