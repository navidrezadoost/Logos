# P0-011D — Organization Project grant management

**State: P0-011D COMPLETE — PROJECT ACCESS MANAGEMENT E2E VERIFIED (isolated).**
Live feature flags are unchanged and OFF. No live migration, deployment or
push was done. Migration 0160 exists only in the isolated database.

## Runtime evidence

| Fact | Value |
|---|---|
| Base revision | `cf905a4764` |
| PostgreSQL | 18.6 on `127.0.0.1:5544`, database `penpot_p011c_browser` |
| Migration ledger | 175, latest `0160-add-logos-organization-project-scope`; `0159` present; neither re-run |
| Isolated backend | `127.0.0.1:6072`, real Undertow stack and signed sessions |
| Backend flags | `enable-logos-organizations`, `enable-logos-organization-projects`, `enable-login-with-password`, `enable-quotes`, render and token flags; `disable-admin-console`; `disable-backend-worker`; SMTP, webhooks, REPLs, audit log and developer interfaces off |
| Isolated frontend | `127.0.0.1:4478`, static proxy over `frontend/resources/public`, both Logos flags injected, Aurora preview flag absent |
| Live runtime | `3449` and `5433` not listening; nothing was started or changed there |
| Frontend build | `compile main` — 1201 files, 7 compiled, 0 warnings |
| Browser suite | 6 tests, 6 passed, 0 failed (24.5 s) |
| Backend suite | `backend-tests.rpc-organization-project-http-test` — 22 tests, 258 assertions, 0 failures |
| Evidence | `docs/reports/p0-011/evidence/p0-011d-*.json` |

Final isolated database inventory after the acceptance run: 2 Teams, 3
Projects (2 default `Drafts`, 1 Organization Project), 1 File, 1 Organization,
2 Organization memberships and 3 Project grants. The Organization Project
keeps exactly one owner grant for User A; every test grant to User B was
revoked by the test itself.

## What changed

### Backend — `backend/src/app/rpc/commands/projects.clj`

- `get-logos-organization-project-grants` now returns `:email` beside the
  profile id, name and role, so the panel can address a grant without
  exposing anything new.
- New `update-logos-organization-project-grant` and
  `delete-logos-organization-project-grant`. Both are closed-schema,
  authenticated commands gated by `assert-organization-projects-enabled`,
  run inside `db/tx-run!`, and emit webhook events plus audit props.
- The command derives the permission bits from a fixed role map
  (`project-owner`, `project-admin`, `project-editor`, `project-viewer`).
  The request cannot submit `is-owner`, `is-admin`, `can-edit`,
  `organization-id` or any other extra key.
- `lock-active-organization-project!` locks the Project row and reads the
  Organization scope from the database. A standalone, deleted or
  non-active-Organization Project returns not-found.
- `check-grant-management!` locks the caller's own `project_profile_rel` row
  and requires a direct owner or admin grant. Team membership, Organization
  governance and Organization membership are not enough, and the denial uses
  the same not-found result as a missing Project.
- `check-role-authority!` lets an owner delegate every role and an admin
  delegate only `project-editor` and `project-viewer`.
  `check-target-authority!` stops an admin from changing or revoking an owner
  or another admin.
- `check-last-owner!` counts the other owners inside the same transaction and
  refuses to remove or demote the last effective owner.
- The grant write is `INSERT … ON CONFLICT (project_id, profile_id) DO UPDATE`,
  so a duplicate grant keeps one row. The delete is a no-op when the row is
  absent, so a repeated revocation succeeds without writing.
- No Team membership, Team-wide grant or sibling Project grant is ever
  written.

### Frontend — `ui/dashboard/organizations.cljs`, `organizations.scss`, `en.po`

- The read-only Access Panel is now a management surface. It lists every grant
  with its role, offers a role selector and a remove button on rows the caller
  may manage, and carries an add form with an email field and a role selector.
- Rows are editable when the caller is an owner, or when the row role is
  editor or viewer. The panel and its toggle stay hidden for callers without a
  management grant.
- Each mutation posts the command, shows a translated error for
  `invalid-profile`, `insufficient-permissions`, `last-owner`, not-found,
  validation and feature-disabled responses, and reloads the grant list after
  success.
- The Organization Project list, Create Project flow and Workspace navigation
  are unchanged.

### Tests

- `backend/test/backend_tests/rpc_organization_project_http_test.clj` — three
  new tests: `organization-project-grant-delegation`,
  `organization-project-grant-revocation` and
  `organization-project-grant-last-owner-and-state`. The existing suite now
  enables the audit collector and covers grant and revoke audit events.
- `frontend/playwright/ui/specs/logos-organization-projects.spec.js` — the
  Access Panel is exercised through real UI actions: last-owner error, grant,
  role change, duplicate grant, revoke, repeated revoke and unknown email.
  The external-grantee and Team-member tests now grant and revoke through the
  RPC commands instead of writing the database directly.

## Acceptance matrix

| # | Check | Evidence |
|---|---|---|
| 1 | Authorized grant | `organization-project-grant-delegation`: owner grants editor, one row, 200 |
| 2 | Unauthorized grant denied without writes | Team member and Organization member get not-found, grant count stays 0 |
| 3 | Allowed and forbidden role changes | Owner promotes and demotes any role; admin limited to editor/viewer; admin cannot touch owner or admin |
| 4 | Duplicate grant behavior | Repeated update keeps one row; browser panel shows one row |
| 5 | Revocation and repeated revocation | Delete removes the row; second delete returns 200 and writes nothing |
| 6 | Last-owner protection | `last-owner` on revoke and on demote; passes once a second owner exists |
| 7 | External grantee without Team membership | Grantee reads the File, Team membership count stays 0, Team row is `organizationProjectGrantee` |
| 8 | Immediate denial after revocation | Next `get-file` returns not-found; live WebSocket subscription stops receiving messages |
| 9 | Organization disabled or archived | Archived Organization returns not-found for update and delete |
| 10 | Standalone Project compatibility | Default `Drafts` Project rejects grant commands; native Team and Project navigation still works |
| 11 | Feature flag OFF behavior | With only `logos-organizations` the command returns `feature-disabled`; browser flag-OFF test hides the Organization surface |

Browser tests cover login and Organization selection, creating an
Organization Project through the UI, dashboard listing and reload, opening the
Workspace, the external grantee, the Team member without a grant, revocation,
flag OFF and standalone Project compatibility.

## Validation

| Check | Result |
|---|---|
| `cljfmt check` on `projects.clj`, the HTTP test and `organizations.cljs` | clean |
| `prettier --check` on the Playwright spec | clean |
| `stylelint` on `organizations.scss` | clean |
| `git diff --check` | clean |
| `clj-kondo` | not installed on this machine; lint was not run |

## Remaining activation blockers

- Migration 0160 is applied only in the isolated database. Live stays at
  ledger 174 with the Organization flags OFF.
- The Access Panel grants access by profile email. There is no Organization
  member directory or member-management module in this slice, so an operator
  must know the target email.
- Live activation still waits on the P0-010B3 operator credentials and the
  live runtime decision; this slice does not change that state.

## Next slice

Organization membership and directory management, then Organization Project
creation policy for non-owner Organization members. Both must reuse the
`project_profile_rel` grant model this slice now manages.
