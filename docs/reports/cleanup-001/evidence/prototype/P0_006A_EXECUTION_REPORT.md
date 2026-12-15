# LOGOS-P0-006A execution report

## Outcome

Implemented a locally runnable Logos workspace at
`$HOME/Documents/Github/Logos-Native`. It completes the Dashboard → Project →
File → Editor → Save → Reopen journey with IndexedDB and the qualified
Rust/WASM geometry client. It does not claim Penpot archive compatibility,
full product parity, backend support, or production readiness.

## Acceptance gates

| Gate | Result | Evidence |
|---|---|---|
| N0 — P0-003/004/005 code and tests preserved | Pass | `SOURCE_PROVENANCE_MANIFEST.json`; P0-003/004 reports and 20/52 differential results |
| N1 — Durable Git repository | Pass | Branch `feature/native-workspace-p0-006a`; local repository at the path above |
| N2 — Reference pinned and clean | Pass | Commit `aa12e5208136804cbf8f80870bd4f36c69bee438`; final status checked |
| N3 — Native-only build and runtime | Pass | Native pnpm, Cargo, Vite and Playwright logs; no Docker/container use |
| N4 — Minimal Penpot-aligned document | Pass | `docs/contracts/MINIMAL_DOCUMENT_CONTRACT.md` and compatibility boundary |
| N5 — IndexedDB repository operations | Pass | `docs/architecture/LOCAL_PERSISTENCE_DESIGN.md`; browser persistence report |
| N6 — Dashboard project creation | Pass | `docs/reports/BROWSER_ACCEPTANCE_REPORT.md` and browser evidence |
| N7 — File creation and Editor navigation | Pass | Browser evidence; direct cold-start flow |
| N8 — Cold hydration from stored document | Pass | Browser evidence and saved document; direct route reopened in fresh Chromium process |
| N9 — Rust/WASM geometry edits | Pass | 20 matrix, 52 geometry, 5 adapter tests; four playground browser tests |
| N10 — Save acknowledgment after commit | Pass | IndexedDB transaction behavior and persistence E2E; failure/retry scenario |
| N11 — Refresh and reopen | Pass | Same-profile browser relaunch and direct URL assertions |
| N12 — File isolation | Pass | Second file remains empty while first file retains shapes |
| N13 — Failed writes and stale state | Pass | Injected failure/retry and stale-tab conflict browser checks |
| N14 — Direct routes and invalid IDs | Pass | Direct file URL and unknown/deleted route browser checks |
| N15 — Browser E2E | Pass | 13 Logos checks and four geometry playground checks in `e2e.log` |
| N16 — Geometry differential suites | Pass | 20 matrix and 52 geometry cases, zero mismatches each |
| N17 — Local manual runbook | Pass | `docs/reports/LOCAL_MANUAL_ACCEPTANCE.md`; native build and browser runs completed |
| N18 — Performance recorded | Pass | `docs/reports/NATIVE_WORKSPACE_PERFORMANCE_REPORT.md` |
| N19 — Protected resources preserved | Pass | Pinned reference clean; no Docker, protected Logos DB/worktree, or remote touched |
| N20 — Portable review package and checksums | Pass | `P0_006A_REVIEW.zip` and external SHA-256 sidecar, delivered beside the repository |

Detailed run outputs, sanitized browser evidence, the logical saved-document
snapshot, and the editor screenshot are under
`docs/reports/p0-006a-evidence/`.

## Answers to the CTO review questions

1. **Permanent repository:** `$HOME/Documents/Github/Logos-Native`, branch
   `feature/native-workspace-p0-006a`.
2. **Imported implementation:** P0-003 affine matrix core, P0-004 geometry
   primitives and differential corpus, and P0-005 Rust/WASM/React playground.
   The geometry core files stayed byte-identical. The shared typed client was
   moved to `packages/geometry-client`; the adapter has one additive
   Rust-computed rotation-transform export. Per-file source and destination
   hashes are in `SOURCE_PROVENANCE_MANIFEST.json`.
3. **Penpot reference:** Yes. The protected checkout remains pinned at
   `aa12e5208136804cbf8f80870bd4f36c69bee438` with a clean worktree.
4. **Start without Docker:** Yes. Native Node/pnpm, Rust, Vite and Chromium are
   sufficient. No database or backend is required.
5. **Create a project:** Yes, from Dashboard.
6. **Create a design file:** Yes, from a project view.
7. **Load saved content:** Yes. The direct file route starts a cold app, loads
   IndexedDB, initializes WASM, hydrates the saved document, and draws its
   shapes.
8. **Rust/WASM editing:** Yes. Shape creation, movement, resizing, rotation,
   transforms, and geometry-derived bounds use the shared Rust/WASM client.
9. **Refresh/reopen:** Yes, verified after refresh and after Chromium process
   restart with the same persistent profile.
10. **Autosave acknowledgment:** Yes. The UI reports Saved only after the
    IndexedDB transaction completes. Writes serialize; failures remain dirty
    and can be retried.
11. **File isolation:** Yes, verified with two files in one project.
12. **Unknown fields:** Yes for document, page, and shape fields in the tested
    local structured-clone/update path. This does not establish Penpot codec
    compatibility.
13. **Storage/concurrency limits:** IndexedDB is browser-local and has no
    server backup, cross-device sync, or automatic merge. A stale tab is
    blocked by `storageRevision` and must reload. Local revisions do not
    change Penpot `revn`/`vern`. There is no export/backup action yet.
14. **Browser tests:** 13 Logos acceptance checks plus four geometry playground
    regressions passed. See the browser report for the scenario list.
15. **Performance:** At 1,000 shapes, this run measured 5.3 ms geometry
    preparation, 21.4 ms save acknowledgment, 0.2 ms WASM batch, 0.6 ms canvas
    draw, and 81.0 ms synthetic interaction-to-canvas. The latter includes
    automation and animation-frame scheduling; it is not geometry latency.
    No long tasks were reported. The performance report gives method and
    limits.
16. **Go/PostgreSQL replacement:** Implement the same asynchronous repository
    interface behind a native Go API, add PostgreSQL storage and server
    revisions, then qualify migration/concurrency behavior. The editor
    interaction code can continue to depend on the repository interface.
17. **Local use:** Follow `docs/reports/LOCAL_MANUAL_ACCEPTANCE.md` for
    dependency install, WASM build, server start, edit/save/reopen, stop, and
    task-owned data reset steps.
18. **Protected resources:** Yes. The pinned Penpot reference is unchanged
    and clean. No Docker, protected Logos database/worktree, or remote was
    accessed or changed.

## Toolchain note

This machine's installed compiler was Rust 1.93.0 under the `stable` alias;
the exact named 1.93.0 Rustup toolchain was not installed. Checks passed with
the alias and exact compiler version, using a transient per-command override.
The repository pins 1.93.0 and its WASM target. No user or global toolchain
configuration changed.

## Branch and commit

Branch: `feature/native-workspace-p0-006a`.

Commit: see the repository's final `git rev-parse HEAD` after qualification.
No push or merge was performed.

## Final status

**NATIVE LOGOS WORKSPACE QUALIFIED**

The local application successfully executes the complete Dashboard → Project
→ File → Editor → Save → Reopen journey, and all mandatory native acceptance
gates pass.
