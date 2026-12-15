# LOGOS-P0-006R execution report

## Decision

**REAL LOGOS APPLICATION BLOCKED**

The certified Penpot source was cloned into the durable repository and its
real application modules are present. The native runtime was not built or
started because the resource preflight failed. The editor, authentication,
branding, project-navigation, and browser gates remain unqualified.

The current P0-006A repository remains untouched at commit
`cbc8161e5e125d13b2d65f8fba7cbd0d042799fa`. Its correct classification is
**TECHNICAL PROTOTYPE QUALIFIED**, not a product-qualified Logos application.
It is not the application at the new repository or a substitute for Penpot.

## Repository

- Path: `$HOME/Documents/Github/Logos-Penpot-Native`
- Branch: `recovery/full-penpot-logos-native`
- Base commit: `aa12e5208136804cbf8f80870bd4f36c69bee438`
- Base: the pinned commit; only this recovery report package is untracked.
- No Penpot product source edits were made.
- Penpot source: `/tmp/logos-penpot-reference-p0-r1/source` remains unchanged.
- Prototype: `$HOME/Documents/Github/Logos-Native` remains on its prior branch
  and commit; no IndexedDB data or geometry files were touched.

## R0 result

Static source inspection found the real Penpot application, including
authentication UI, dashboard, workspace and data flows, common file model,
backend authentication and permission code, Rust/WASM renderer, and exporter.
This confirms source availability only; it does not prove a running browser
application.

Native runtime qualification was blocked before build or service startup:

- Host memory: 30 GiB installed, about 1.8 GiB available at the check.
- Swap: 8.8 GiB in use, about 104 KiB free.
- PostgreSQL: client tools report 18.6; no service answered on the default
  local socket/port. Existing PostgreSQL processes were left untouched.
- Valkey: the `valkey-server` executable was not on PATH. Existing Valkey
  processes already bind port 6379; they were not reused or changed.
- Frontend tooling: Node 26.10.0 is present; `pnpm` and Corepack are absent
  from PATH. The source pins pnpm 12.16.1.
- Renderer: Rust 1.93.0 and `wasm32-unknown-unknown` are present; `emcc` is
  absent from PATH.
- Ports 4174 and 4175 were free during preflight. Neither application was
  started on those ports.

The reference source checkout is 4.1 GiB including ignored dependencies and build
outputs. The Git object store is about 410 MiB. Disk space was sufficient;
memory pressure and unavailable isolated database/cache services were the
runtime blockers. No build was started that could compete with the active
host processes or exhaust memory. No Docker command was run.

## Gate status

| Gate | Status | Evidence |
|---|---|---|
| R0 — Genuine Penpot native runtime | Blocked before build | `docs/reports/p0-006r/NATIVE_PENPOT_RUNTIME_REPORT.md` |
| R0 — Real editor browser baseline | Not run | `docs/reports/p0-006r/REAL_EDITOR_BROWSER_BASELINE.md` |
| R1 — Logos branding | Not started, as required | `docs/reports/p0-006r/LOGOS_BRANDING_CHANGESET.md` |
| R2 — Username/password auth | Not started, as required | `docs/reports/p0-006r/USERNAME_PASSWORD_AUTH_CONTRACT.md` |
| R3 — Project navigation | Not started, as required | `docs/reports/p0-006r/FIGMA_LIKE_INFORMATION_ARCHITECTURE.md` |
| R4 — Full editor | Not run | `docs/reports/p0-006r/FULL_EDITOR_ACCEPTANCE_REPORT.md` |
| R5 — Native runbook | Blocked pending R0 | `docs/reports/p0-006r/NATIVE_LOGOS_LOCAL_RUNBOOK.md` |
| R6 — End-to-end acceptance | Not run | `docs/reports/p0-006r/FEATURE_REGRESSION_MATRIX.md` |

No Logos branding, login redesign, project-navigation changes, database
migrations, or editor changes were made. P0-006B remains suspended. The
historical Logos source archive was not present in the supplied attachment or
searched local repository paths, so none of its code was reused.

## To resume

Free enough host memory for a native Penpot build and browser session, with
swap available. Provide or make available isolated native PostgreSQL and
Valkey services on task-owned ports; do not stop or reuse the existing
services. Provide the historical Logos archive path if its components should
be considered. Then continue R0 from this clone before changing branding or
authentication.

Do not point `4174` at this checkout until the real application passes the
browser workflow. It remains free; the P0-006A prototype remains a separate
technical prototype.
