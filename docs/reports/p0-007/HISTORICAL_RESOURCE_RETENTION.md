# Historical resource retention

The retired `$HOME/Documents/Github/Logos-Native` checkout is absent. The
active worktree list contains only `Logos-Penpot-Native`; the retired checkout
has no active process cwd or open file handles. Its exact task backup
`docs/reference-evidence/prototype/Logos-Native-cbc8161.bundle` passes
`git bundle verify` and reports complete history. The migration manifest
records 70 files; every destination SHA-256 matches the manifest's recorded
source and destination hashes. The old checkout is gone, so P0-007 verifies
the preserved destinations against recorded source hashes, not against the
original source files. Rust sources remain under `experimental/logos-geometry/`.

The retired browser application, Dashboard and IndexedDB architecture have no
runtime imports in the active Penpot product. No browser IndexedDB data was
read or deleted.

The last recorded legacy-resource inventory is
[`REMAINING_RESOURCES_AND_RISKS.md`](../cleanup-001/REMAINING_RESOURCES_AND_RISKS.md).
It lists old Penpot reference services, a stopped PostgreSQL container with an
unowned data volume, generic Penpot volumes, and data owned by older main
containers. Their present state and ownership were not re-probed in P0-007;
they remain untouched. No Docker command, container, database, volume, image or
network was used or changed for this task.

No new cleanup is blocked on these uncertain historical resources.
