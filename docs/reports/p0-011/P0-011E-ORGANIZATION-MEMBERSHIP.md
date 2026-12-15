# P0-011E — Organization membership and directory

**State: P0-011E COMPLETE — ORGANIZATION MEMBERSHIP E2E VERIFIED (isolated).**
Live feature flags are unchanged and OFF. No live migration, deployment or
push was done. No schema change was needed: the roster uses the
`logos_organization_member` table from migration 0159.

## Runtime evidence

| Fact | Value |
|---|---|
| Base revision | `1e9758d1a3` |
| PostgreSQL | 18.6 on `127.0.0.1:5544`, database `penpot_p011c_browser` |
| Migration ledger | 175, latest `0160-add-logos-organization-project-scope`; unchanged by this slice |
| Isolated backend | `127.0.0.1:6072`, real Undertow stack and signed sessions |
| Backend flags | `enable-logos-organizations`, `enable-logos-organization-projects`, `enable-login-with-password`, `enable-quotes`, render and token flags; `disable-admin-console`; `disable-backend-worker`; SMTP, webhooks, REPLs, audit log and developer interfaces off |
| Isolated frontend | `127.0.0.1:4478`, static proxy over `frontend/resources/public`, both Logos flags injected, Aurora preview flag absent |
| Live runtime | `3449` and `5433` not listening; nothing was started or changed there |
| Frontend build | `compile main` — 1201 files, 7 compiled, 0 warnings |
| Browser suite | 9 tests, 9 passed, 0 failed |
| Backend suite | `backend-tests.rpc-organization-project-http-test` — 25 tests, 350 assertions, 0 failures |
| Evidence | `docs/reports/p0-011/evidence/p0-011e-*.json` |

Final isolated database inventory after the acceptance run: 1 Organization,
2 active memberships (owner and member), 3 Projects, 3 Project grants, ledger
175. User B keeps the Organization membership and loses the Project grant,
which is the intended independence between the roster and content access.

## What changed

### Viewer Project discovery

- `projects.clj` — `sql:organization-projects-for-profile` and the
  Organization branch of `sql:all-projects` no longer require an owner, admin
  or edit bit. The join to `project_profile_rel` already limits the row to the
  caller's own grant, so a `project-viewer` grant now discovers the Project
  with `is-owner`, `is-admin` and `can-edit` all false.
- Reads were already scope-aware: `get-organization-project-permissions`
  returns `can-read` for any grant. The fix restores discovery only; edit and
  management routes keep their checks.

### Organization membership

`logos_organizations.clj` gains four commands. All are closed-schema,
authenticated, gated by `enable-logos-organizations`, and run inside
`db/tx-run!`:

| Command | Rule |
|---|---|
| `get-logos-organization-members` | Any active member of an active Organization may read the roster; everyone else gets not-found |
| `create-logos-organization-member` | Owner or admin only. Resolves an active profile by email, reactivates a removed membership, and treats a duplicate active add as a no-op that keeps the existing role |
| `update-logos-organization-member-role` | Owner or admin only. Promoting a new owner transfers ownership: the previous owner becomes admin in the same transaction, so exactly one active owner remains |
| `delete-logos-organization-member` | Owner or admin only. Marks the membership removed and keeps the row; a repeated removal is a successful no-op |

Delegation rules: an owner may assign any Organization role; an admin may
assign only `organization-member` and cannot change or remove an owner or
another admin. A member cannot remove itself, and the last active owner
cannot be demoted or removed. The Organization row is locked `FOR UPDATE`
for every write, and the active-owner partial unique index is translated into
the `organization-owner-exists` validation error.

Every mutation emits a webhook event and audit props naming the Organization,
the target profile and the role. Ownership transfer also records
`:prev-owner-id`, mirroring `update-team-member-role`.

### Frontend

- `ui/dashboard/organizations.cljs` — the Organization row gains a Members
  toggle and a directory panel: member list with roles and lifecycle status,
  role selector and remove button on rows the caller may manage, and an add
  form with email and role. Removed rows stay visible with a Removed marker
  and no actions. Errors are translated for invalid profile, insufficient
  permissions, last owner, owner conflict, self removal and not-found.
- The Project Access Panel gains a member picker. It lists the Organization
  roster and fills the email field, while the email input stays available so
  an external profile can still be granted.
- `translations/en.po` and `organizations.scss` carry the new strings and
  styles.

### Tests

- `backend/test/backend_tests/rpc_organization_project_http_test.clj` — three
  new HTTP tests: `organization-membership-directory`,
  `organization-membership-authorization` and
  `organization-project-viewer-discovery`.
- `frontend/playwright/ui/specs/logos-organization-projects.spec.js` — three
  new browser tests: viewer discovery and read-only Workspace, member
  directory management, and choosing a Project grant from the directory.

## Acceptance matrix

| # | Check | Evidence |
|---|---|---|
| 1 | Viewer discovery and Workspace navigation | Viewer grant appears in both listings with all flags false; files view opens read-only; File opens in the Workspace; hidden sibling Project stays 404 |
| 2 | Member listing | Owner and member read the roster; a non-member gets 404 |
| 3 | Member addition | Owner and admin add existing profiles by email; unknown email returns `invalid-profile` |
| 4 | Role changes | Owner promotes and demotes; admin manages plain members only |
| 5 | Removal | Status becomes `removed`, row is kept, repeated removal is a no-op |
| 6 | Unauthorized operations | Non-members and plain members get 404 with no writes; forged fields return `params-validation` |
| 7 | Last-owner protection | Demote and remove of the only owner return `last-owner`; self removal returns `cant-remove-yourself` |
| 8 | Organization lifecycle | Archived Organization denies listing, add, role change and removal |
| 9 | Directory-based Project grants | The Access Panel picker lists members and grants the selected profile |
| 10 | External grantee compatibility | Email entry still grants a profile outside the roster; Team membership is never created |
| 11 | Standalone Project compatibility | The viewer's own Drafts Project stays in `get-all-projects`; native Team and Project navigation unchanged |

## Validation

| Check | Result |
|---|---|
| `cljfmt check` on the changed `.clj` and `.cljs` files | clean |
| `prettier --check` on the Playwright spec | clean |
| `stylelint` on `organizations.scss` | clean |
| `git diff --check` | clean |
| `clj-kondo` | not installed on this machine; lint was not run |

## Remaining activation blockers

- Migration 0160 and the Logos Organization tables exist only in the
  isolated database. Live stays at ledger 174 with the Organization flags
  OFF.
- Organization Project creation for ordinary Organization members is still
  restricted to owners and admins; that policy needs its own decision.
- Live activation still waits on the P0-010B3 operator credentials and the
  live runtime decision.

## Next slice

Decide Organization Project creation eligibility for ordinary members, then
apply the same directory picker to any remaining access surfaces. Branching,
UI Kit and Design System work stays out of scope.
