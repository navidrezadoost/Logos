# P0-011B-R2 — Organization Project route coverage

**State: ISOLATED AUTHORIZATION E2E VERIFIED.** `logos-organization-projects`
stays off in every non-isolated runtime. Nullable `project.organization_id`
remains the sole scope field; there is no `scope_kind` column or second state
machine. Migration 0160 is present only in the isolated database.

## Runtime evidence

| Fact | Value |
|---|---|
| Source revision | `73f9847d34` (base `f19c8e41bd`) |
| PostgreSQL | 18.6 on `127.0.0.1:5544`, database `penpot_p011b_r2` |
| Migration ledger | 175, latest `0160-add-logos-organization-project-scope` (not re-run) |
| Isolated HTTP runtime | `127.0.0.1:34519`, real Undertow middleware and signed sessions |
| Isolated flags | `:enable-quotes :disable-file-validation :disable-admin-console :enable-logos-organizations :enable-logos-organization-projects` |
| Workers, SMTP, webhooks, REPLs, admin/developer interfaces | off in the acceptance runtime (webhook dispatch tested through the real event handler with a fake runner) |
| Integration suite | `backend-test.rpc-organization-project-http-test` — 16 tests, 168 assertions, 0 failures |
| Browser runtime | backend `127.0.0.1:6072`, frontend `127.0.0.1:4478` (qualified Organization-capable build, Aurora preview flag stripped) |
| Browser evidence | `docs/reports/p0-011/evidence/` |

The suite runs against a run-owned database, resets it per fixture, and never
contacts the live database (`5433`) or the live frontend. Test identities are
created through the supported profile helpers and log in through the real
`login-with-password` endpoint to obtain signed session cookies; no token is
fabricated.

## Route dispositions

Each row states one explicit disposition. "Verified" means a real HTTP/RPC or
WebSocket request through the running middleware produced the stated result.

| Route / boundary | Disposition | Evidence |
|---|---|---|
| `login-with-password`, session cookie | Verified authorized access | Real POST returns 200 and a signed `auth-token` cookie; `get-profile` succeeds with it. |
| `create-logos-organization` | Verified authorized access and denial | Owner creates one Organization (200); forged `role` and blank/oversized names are rejected (400). |
| `get-logos-organizations` | Verified authorized access and isolation | Owner lists the created Organization; a second user's list omits it. |
| `create-logos-organization-project` | Verified authorized access and denial | Allowed only with both flags, active Organization owner/admin, and Team edit rights; flag-off, non-governor, and Team-only callers are denied. Quota denial writes nothing. |
| `get-projects` (Team listing) | Verified authorized access and denial | Scoped Project appears only with an active Organization and a direct Project grant; Team-only member and revoked grantee are excluded. |
| `get-all-projects` (dashboard) | Verified authorized access and denial | Scoped Project appears for a grantee and disappears on revocation; absent for an ungranted Team member. |
| `get-project` | Verified authorized access and denial | Direct grantee reads the Project; ungranted caller gets not-found. |
| `get-file`, Workspace bootstrap | Verified authorized access and denial | Owner and direct grantee read (200); Team-only member, ungranted user, and revoked grantee get 404 with no leaked metadata. |
| `search-files`, recent/deleted Team views | Verified authorized access and denial | Scoped Files are filtered by active Organization and direct Project grant; revoked and Team-only callers see none. |
| `/assets/by-id` (media, thumbnails, file-data) | Verified authorized access and denial | Owner 204; Team-only member 404; anonymous 404; direct grantee 204 then 404 after revocation; disabled Organization 404. |
| `/assets/by-file-media-id` | Verified authorized access and denial | Media retrieval follows the same File grant rule. |
| `get-font-variants` (team/file/project) | Verified authorized access and denial | Team member with a grant reads all three scopes; Team-only member denied; direct grantee reads by file/project but not Team-wide; revocation denies. Standalone Team in a mixed Team keeps native behavior. |
| `download-font`, `download-font-family` | Verified authorized access and denial | Authorized download returns an `assets/by-id` URI and family bytes; ungranted member gets 404. |
| `export-file` (SSE) | Verified authorized access and denial | Authorized stream completes; ungranted export is denied. |
| `export-binfile` / `import-binfile` (multipart SSE) | Verified authorized access and denial | Authorized import streams with file-ids; unauthorized import 404s; Team feature metadata is read without Team membership. |
| `create-share-link`, `delete-share-link`, `get-view-only-bundle` | Verified intentionally unavailable for Organization scope | Scoped share-link creation is denied; standalone share links still work. |
| WebSocket `/ws/notifications` file topic | Verified authorized access and revocation | Authorized subscribers receive `:join-file` and `:file-change`; after revocation the active connection stops receiving `:file-change`; Team-only member gets `:error` and no `:join-file`. |
| Webhook dispatch boundary | Verified authorized access and denial | Six Organization-scoped event shapes are suppressed; a standalone event reaches the Team hook; loopback SSRF is recorded as `blocked-request`. |
| Duplicate, move, Team duplication | Verified intentionally unavailable for Organization scope | Scoped Project/Team duplicate and cross-Team move fail closed before writes (isolated tests). |
| Comments and library viewer data | Verified authorized access and denial (SQL) | Comment queries and viewer library filtering exclude ungranted scoped Files. |
| Plugin commands | Verified profile-owned | Plugin routes stay profile-owned; no scoped File/Project data path added. |

## Defects found and fixed by the integration run

1. `files.clj` `::get-file` — a direct Organization Project grantee who was not a
   Team member got 404 because `teams/get-team` re-applied membership. It now
   falls back to `teams/get-team-for-file` for feature metadata after the
   scope-aware check passes.
2. `permissions.clj` `has-team-asset-read-permissions?` — the conservative
   "every scoped Project must grant" rule blocked legitimate users. It now
   allows a Team font read when the caller has a grant to at least one scoped
   Project; Teams without scoped Projects keep native behavior.
3. `fonts.clj` `::get-font-variants` — removed the redundant Team-wide check on
   the `project-id` and `file-id` branches; the scope-aware File/Project check
   already authorizes. The Team-wide branch keeps the check.
4. `binfile.clj` `import-binfile` — reading the Team with a raw JDBC row left
   `features` as a `PgArray` and broke feature decoding. It now uses
   `bfc/get-team` so the array is decoded.
5. `webhooks.clj` `update-webhook!` — a failed delivery NPE'd because the update
   used `return-keys` and read `:error-count`. It now uses `returning error_count`
   with `exec-one!`.

## Browser acceptance

Against the isolated runtime with the qualified Organization-capable build
(Aurora preview flag stripped from the served `config.js`):

- Organization UI spec (`logos-organizations.spec.js`): login, create
  Organization through the dashboard, server-backed list/reload, second-user
  isolation, and flag-off gating all pass.
- Organization Project workflow (Project created through the real
  `create-logos-organization-project` RPC because the build has no Project
  creation UI yet): owner opens the Workspace (`viewport` renders); a native
  Team member with no Project grant is denied read, listing, and Workspace; an
  explicit Project grant permits read, listing, and Workspace; revocation
  immediately denies read, listing, and Workspace. Evidence in
  `docs/reports/p0-011/evidence/project-e2e.json`.

The full Organization Project creation UI workflow is pending P0-011C. The
build does not expose it, and this task did not add UI.

## Tooling

`cljfmt` (via the backend `:dev` classpath) reports all changed Clojure files
formatted correctly. `git diff --check` passes. `clj-kondo` is not installed in
the available toolchain (no binary on `PATH`, none in `~/.m2`, none in
`node_modules`), so the project lint target could not run. This is recorded as a
limitation, not a pass.

## Final inventory and limits

After the final focused suite, the isolated database holds migration ledger 175
and no residual scoped rows (the suite resets per fixture). The browser-created
records are preserved in the snapshot database `penpot_p011b_r2_browser` (7
Organizations, 5 scoped Projects, ledger 175). No live database, live frontend,
migration, backup, or rollback was touched.

`logos-organization-projects` remains off outside the isolated runtime. Enabling
it for real users still requires the P0-011C creation UI and the remaining
auxiliary-route review noted above; this report is not approval to enable it.
