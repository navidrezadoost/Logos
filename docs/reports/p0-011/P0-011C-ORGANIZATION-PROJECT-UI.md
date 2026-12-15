# P0-011C — Organization Project dashboard and Workspace

**State: P0-011C COMPLETE — ORGANIZATION PROJECT UI E2E VERIFIED (isolated).**
Live feature flags are unchanged. No live migration, deployment or push was
done. Migration 0160 exists only in the isolated database.

## Runtime evidence

| Fact | Value |
|---|---|
| Base revision | `bf5f62fdad` |
| PostgreSQL | 18.6 on `127.0.0.1:5544`, database `penpot_p011c_browser` |
| Migration ledger | 175, latest `0160-add-logos-organization-project-scope`; `0159` present; neither re-run |
| Isolated backend | `127.0.0.1:6072`, real Undertow stack and signed sessions |
| Backend flags | `logos-organizations`, `logos-organization-projects`, `login-with-password`, `onboarding`, `quotes`, render and token flags; `disable-admin-console`; `worker?=false`; SMTP, webhooks, REPLs and developer interfaces off |
| Isolated frontend | `127.0.0.1:4478`, static proxy over `frontend/resources/public`, both Logos flags injected, Aurora preview flag absent |
| Live runtime | `3449` and `5433` not listening; nothing was started or changed there |
| Frontend build | `compile main` — 1201 files, 452 compiled, 0 warnings |
| Browser suite | 5 tests, 5 passed, 0 failed (23.7 s) |
| Backend suite | `backend-tests.rpc-organization-project-http-test` — 19 tests, 191 assertions, 0 failures |
| Evidence | `docs/reports/p0-011/evidence/p0-011c-*.json` |

## What changed

### Backend

- `projects.clj` — new `get-logos-organization-projects` returns the active
  Organization Projects the caller reaches through an explicit
  `project_profile_rel` grant. Organization membership alone is excluded.
  New `get-logos-organization-project-grants` returns the grant list to a
  Project owner or admin; every other caller gets not-found. `get-project`
  now returns the effective `:permissions` so the Workspace can honor a
  Project grant that allows editing.
- `teams.clj` — `get-team` falls back to a read-only Team row when the caller
  holds an explicit grant to an active Organization Project in that Team. The
  row carries `:organization-project-grantee true` and viewer flags. It never
  inserts membership and never grants Team-wide access.

### Frontend

- `ui/dashboard/organizations.cljs` — Organization Project list, Create
  Project form using `create-logos-organization-project`, role labels, file
  count, Organization context, and a read-only grant panel for Project
  owners/admins. Success fetches the new Project and opens its files view.
- `ui/workspace.cljs`, `data/workspace.cljs` — the Workspace resolves the Team
  through `lookup-team` and treats the Project grant as the effective edit
  right, so an external grantee gets the normal toolbar.
- `data/helpers.cljs` — `team-scoped-listing-denied?` marks a caller that
  reaches the Team only through a Project grant.
- `data/dashboard.cljs`, `data/fonts.cljs`, `data/team.cljs`,
  `data/comments.cljs` — a grantee skips the Team-scoped project, font,
  member and unread-comment requests that would only return 404. The granted
  Project and File routes stay authorized by the Project grant.
- `translations/en.po` — messages for the new surface.

### Tests

- `backend/test/backend_tests/rpc_organization_project_http_test.clj` — three
  new HTTP tests: listing respects grants, external grantee Team bootstrap,
  and grant listing is admin-only.
- `frontend/playwright/ui/specs/logos-organization-projects.spec.js` and
  `frontend/playwright/logos-organization-projects.config.js` — five browser
  tests against the isolated runtime.

## Acceptance results

| Required check | Result | Evidence |
|---|---|---|
| Normal login and Organization selection | Pass | Fresh context logs in with `login-with-password` through the form; `get-profile` returns the same email; the created Organization and Project are listed |
| Create Organization Project through the UI | Pass | Form submits `create-logos-organization-project`; browser lands on the new Project files view |
| Dashboard listing and reload | Pass | Project row shows name, Organization, `1 file` and `Project owner`; survives a reload |
| Open the Workspace | Pass | `new-file` opens the Workspace; `viewport` and `workspace-toolbar` visible |
| External grantee without Team membership | Pass | `get-team` returns viewer flags plus `organizationProjectGrantee`; `team_profile_rel` count for the grantee is `0`; Workspace opens with the toolbar |
| Team member without Project grant | Pass | `get-project` returns 404; `get-projects` omits the Project; dashboard shows no Project row and no create button |
| Grant revocation | Pass | After the grant row is removed, the next navigation and `get-file` are denied |
| Flag OFF behavior | Pass | With both flags stripped from `config.js` the sidebar entry and Organization surface disappear; backend `feature-disabled` denial is covered by the HTTP suite |
| Standalone Project compatibility | Pass | `Drafts` navigation, `new-file` and the standalone files view still work in the same Team |

## Validation

- `cljfmt check` on every changed Clojure/ClojureScript file: all formatted
  correctly.
- `prettier --check` on the new spec and config: pass.
- `stylelint` on `organizations.scss`: pass.
- `clj-kondo` is not installed on this machine, so no Clojure lint result is
  claimed.

## Isolated database inventory after acceptance

| Table | Rows |
|---|---|
| `team` (not deleted) | 2 |
| `project` (not deleted) | 3 (two default `Drafts`, one Organization Project) |
| `file` (not deleted) | 1 |
| `logos_organization` | 1 |
| `logos_organization_member` | 2 |
| Organization Projects | 1 |

The test Organization, Project, File and grants are preserved. No schema
change, cleanup or rollback was run.

## Remaining activation blockers

1. **No grant or revoke command.** There is no
   `create-logos-organization-project-grant` or
   `delete-logos-organization-project-grant` RPC. The browser tests write the
   grant straight into the isolated database to model the future command. The
   access panel is read-only and says so. The missing capability is a grant
   command that checks Organization status, Project owner/admin policy, and
   the target profile, plus a matching revoke command.
2. **Live runtime still off.** The live database (`5433`) and frontend
   (`3449`) are not running; migration 0160 is not applied there and both
   Logos flags stay off. Activation still needs the operator-approved Phase B
   run from P0-010B3.
3. **Team-scoped surfaces stay unavailable to external grantees.** Team
   fonts, Team member lists and Team-wide unread comments are skipped by
   design; only the granted Project, its Files and File-scoped data are
   reachable.
