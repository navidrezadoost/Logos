# LOGOS P0-010B1 — Organization creation vertical slice

Status: implemented and verified in isolation. Live rollout is not authorized.

- Canonical repository: `/home/navidrezadoost/Documents/Github/Logos`
- Branch and HEAD at implementation time: `logos/ui-aurora-r1d1d2c-file-explorer`,
  `08e498ba75`
- Foundation: genuine Penpot CE 2.19.3
- Live runtime (left untouched): Nginx `3449`, backend `6060`, exporter `6061`,
  PostgreSQL `5433`, Valkey `6380`
- Isolated runtime (used for all new tests): restored PostgreSQL `5544`
  (`penpot_restore`), Valkey `6381`, backend `6070`, web proxy `4477`, exporter
  `6071`, object storage under
  `/home/navidrezadoost/.local/state/logos-penpot-native/p0-010b1/iso/objects`

The journey implemented end to end: authenticated user → create organization →
atomic owner assignment → persist → show in the genuine Dashboard → reload →
list the same organization.

## What changed

New files:

- `backend/src/app/migrations/sql/0159-add-logos-organization-tables.sql`
- `backend/src/app/rpc/commands/logos_organizations.clj`
- `backend/test/backend_tests/rpc_logos_organizations_test.clj`
- `frontend/src/app/main/ui/dashboard/organizations.cljs`
- `frontend/src/app/main/ui/dashboard/organizations.scss`
- this report

Edited files:

- `backend/src/app/migrations.clj` — registers step `0159-add-logos-organization-tables`
- `backend/src/app/rpc.clj` — adds `app.rpc.commands.logos-organizations` to the command set
- `common/src/app/common/flags.cljc` — adds the `:logos-organizations` flag, off by default
- `frontend/src/app/main/ui/routes.cljs`, `ui.cljs`, `dashboard.cljs` — add the
  `:dashboard-organizations` route and section
- `frontend/src/app/main/ui/dashboard/sidebar.cljs` — adds the flag-gated sidebar entry
- `frontend/translations/en.po` — adds the ten `logos.organizations.*` strings
- `docs/reports/p0-010/p0-010a-recovery-drill.sh` — recovery-safety follow-ups (see below)
- `docs/architecture/LOGOS_ORGANIZATION_FIRST_SLICE.md` — status update

No change to `project.team_id`, `team`, `team_profile_rel`,
`project_profile_rel`, `file_profile_rel`, existing file payloads, or the
permission resolver. No organization-to-project relation exists in this slice.
The new Logos domain is separate from the Nitrate/Enterprise organization code
in `app.common.types.organization`.

## Data model

`0159-add-logos-organization-tables.sql` adds two tables and nothing else.

`logos_organization`: `id` UUID primary key, `name` (required, nonblank after
`btrim`, at most 160 chars), nullable `description` (at most 2000 chars),
nullable `logo_id` referencing `storage_object(id) ON DELETE SET NULL`, nullable
`created_by` referencing `profile(id) ON DELETE SET NULL`, `status`
(`active`/`disabled`/`archived`), `created_at`, `modified_at`.

`logos_organization_member`: `id`, `organization_id` and `profile_id` foreign
keys with `ON DELETE CASCADE`, server-owned `role`
(`organization-owner`/`organization-admin`/`organization-member`),
`membership_status` (`active`/`disabled`/`removed`), timestamps, a unique
`(organization_id, profile_id)` pair, and a partial unique index that allows at
most one active `organization-owner` per organization. Ownership transfer stays
open: demote or disable the current owner and insert the new one in the same
transaction. Only a single-statement swap collides. The SQL stays inside
PostgreSQL 15 syntax.

## Backend commands and authorization

`app.rpc.commands.logos-organizations` adds two closed-schema commands:

- `create-logos-organization` takes `name` and optional `description`. The
  params schema is closed, so undeclared keys fail validation. `created_by` and
  the owner role come from the authenticated session, never from the caller. The
  organization and its creator's active owner membership are inserted in one
  `db/tx-run!` transaction, so a failure leaves no ownerless organization.
- `get-logos-organizations` returns only organizations where the authenticated
  profile holds an active membership, joined on the session profile id. Guessed
  ids, forged identity fields and cross-user filters cannot widen the result.

Both commands fail closed with `:code :feature-disabled` when
`:logos-organizations` is off, independent of the UI.

## Feature flag

`:logos-organizations` is registered in `app.common.flags` and is off by
default. It gates the two commands and the Dashboard entry. Enabling it does not
touch Team/Project authorization.

## Dashboard UI

`app.main.ui.dashboard.organizations` renders inside the existing Dashboard
router under `:dashboard-organizations`. It provides an entry point, a create
modal with name and optional description, submit and cancel buttons, disabled
submit while saving, client validation matched to the server limits, loading,
empty, list, success and error states. Keyboard support covers `Enter` to submit
and `Escape` to cancel. The list re-reads server data on mount, so reload and
navigation show persisted records. No logo upload exists in this slice; no
control is rendered for it. Test ids used by the browser suite:
`organizations-link-sidebar`, `organizations-section`, `create-organization-button`,
`create-organization-form`, `organization-name-input`,
`organization-description-input`, `organization-submit-button`,
`organization-cancel-button`, `organizations-list`, `organization-item`,
`organizations-empty`, `organizations-loading`, `organizations-error`,
`organization-created-feedback`, `organization-form-error`.

## Test evidence

### Backend and database (isolated)

Focused suite `rpc-logos-organizations-test`: 12 tests, 70 assertions, 0
failures. It covers owner assignment, caller-scoped listing, reload, denied
unauthenticated create and list, flag-off denial with `:code :feature-disabled`,
rejected forged creator/owner/role/permission/logo fields, invalid and oversized
names, rollback when the membership insert fails, rejected second active owner,
rejected membership of an unknown organization, concurrent distinct creates, and
unchanged legacy team/project behaviour.

Regression (`rpc-team-test`, `rpc-project-test`,
`rpc-organization-owner-permissions-test`, `rpc-nitrate-test`): 120 tests, 622
assertions, 0 failures.

### Isolated migration qualification (port 5544, never 5433)

Applied to a restored copy of the P0-010A data. Before: 59 tables, 173 migration
rows. After: 61 tables, 174 migration rows, with exactly one new ledger row,
`0159-add-logos-organization-tables`. Deltas: check constraints 4 → 10, foreign
keys 81 → 85, indexes 167 → 173, unique constraints 65 → 68. Legacy row counts
for projects, files and teams did not change. Twelve constraint drills all
passed, including blank name, oversized name, oversized description, invalid
status, unknown creator, duplicate pair, invalid role, invalid membership status,
unknown organization, a second active owner, an accepted ownership-transfer
sequence, and cascade delete to members. Re-running the runner against the same
step failed on the ledger unique key, so the step is not reapplied.

### Isolated browser acceptance

Spec `logos-iso-organizations-acceptance.spec.js` against the isolated build:
1 passed. It signs in through the password flow, opens the genuine Dashboard,
reaches the section from the sidebar, checks the empty state, rejects blank,
forged and oversized input with HTTP 400, creates an organization with the
keyboard, reads the created UUID back from the server, confirms the listing,
reloads and sees the same UUID, navigates away and back, checks a narrow
viewport, and confirms a second authenticated user cannot see the record. Page
and console errors stayed empty.

### Repository regression against the isolated build

Run headed, matching the repository's native acceptance configuration. All six
native specs passed: dashboard cleanup, dashboard hierarchy, file cards, overlay,
project cards, and Workspace undo/redo. The main Workspace acceptance spec ran
through project creation, navigation, Workspace open, Board/Rectangle/Text
creation and reload persistence in isolation, but its PNG export step is not
verified in isolation (see the gaps section).

Note on the browser mode: an earlier headless run of the project-cards spec
failed at viewport 1180 because a headless Chromium is 10 px wider than a headed
one at every width, which moved the Aurora grid across its `54rem` container
breakpoint. The same spec passes headed on both the isolated build and the live
runtime, with identical geometry (grid width 864 px at viewport 1186 and 858 px
at viewport 1180). This is a harness configuration effect, not a product change.

### Native runtime verification (live, read-only plus one disposable project)

The repository's main acceptance spec passed against the live runtime at
`3449`: Dashboard, project listing and breadcrumb, click and keyboard
navigation, history back and forward, rename, Drafts, Workspace open,
Board/Rectangle/Text creation, backend save HTTP 200, reload persistence, and
PNG export verified by decoding the image and checking more than one colour. Page
and console error lists were empty. The five read-only Dashboard specs also
passed on the live runtime.

## Inventories

Live database, before and after this session:

| table | before | after |
| --- | --- | --- |
| project | 144 | 147 |
| file | 197 | 201 |
| team | 4 | 4 |
| migrations | 173 | 173 |

`migrations` staying at 173 shows the live database was never migrated. The four
extra projects and four extra files are disposable additions created by the
repository acceptance specs, not by the feature:
`P0-008B-R2-1796029317272-...-live` (with `New File 113`),
`D1D1-file-card-1796029363891`, and two `D1C-Drop-Target-...` projects, each
with one file. They were not deleted.

Isolated database, after all runs: projects 153, files 209, teams 4,
`logos_organization` 1, `logos_organization_member` 1, migrations 174. The
isolated organization rows were cleared before the final acceptance run so the
empty-state check could run on a clean state.

## Source and asset identity

The live runtime still serves the accepted assets: `js/main.js`,
`js/main-dashboard.js`, `css/main.css` and `index.html` hash-match the files in
`frontend/resources/public` and keep their 29 November timestamps. The live
`main.css` contains no `main_ui_dashboard_organizations__*` selector; the five
`organizations-section` matches belong to the pre-existing delete-account
settings page. The isolated build holds the only copy of the new UI. The
isolated frontend was rebuilt in place inside its own tree, so live served assets
were never overwritten.

## Recovery safety follow-ups

`docs/reports/p0-010/p0-010a-recovery-drill.sh` now:

- resolves the object-storage root from verified runtime configuration, in this
  order: an explicit `ASSETS_DIR`, the running backend's
  `PENPOT_OBJECTS_STORAGE_FS_DIRECTORY`, then the Nginx `/internal/assets`
  alias, and fails closed when none resolves. The old default pointed at
  `~/.local/state/logos-penpot-native/assets`, which does not exist; the live
  directory is `~/.local/share/logos-penpot-native/assets`. `--print-config`
  resolves and prints the values without touching anything and confirms the
  correct path.
- stops only the isolated instance the run itself starts, through an exit trap
  keyed to the data directory it created. It cannot stop a cluster it did not
  start.
- records whether the backup has an independent copy. None is configured, so the
  script writes an `independent-copy.txt` marker stating that the recovery point
  shares the host and filesystem with the live data.

Because no independent copy exists, live migration rollout stays BLOCKED until a
verified copy lands on a separate device or location. No WAL archiving was
added.

## Remaining gaps

Classified as not run or blocked, and not claimed as passing:

- Isolated PNG export: NOT VERIFIED. The isolated web proxy routes `/api/export`
  to an isolated exporter, and the exporter accepts the job but fails with
  `ResourceRequest timed out` while its internal browser loads the isolated
  frontend, which is a development (unbundled) build. A production-bundled
  isolated build would be needed. Export is verified on the live runtime by the
  main acceptance spec.
- Frontend and backend Clojure lint and format: NOT RUN. `clj-kondo` and
  `cljfmt` are not installed, so `pnpm run lint:clj` and `check-fmt:clj` exit 127
  in both modules.
- SCSS lint and format for the new stylesheet: PASS (stylelint and prettier).
  One stylelint finding, a media-feature range notation error, was fixed and the
  isolated stylesheet was recompiled and re-verified afterwards.
- Unauthorized-access checks beyond the unit suite: NOT RUN. The suite asserts
  that unauthenticated create and list are denied; no separate HTTP-level
  unauthorized probe was executed.
- Migration backup and restore of the new tables: NOT RUN. The additive step was
  applied to a restored copy, but no backup containing the new tables was
  restored.
- Live migration rollout: BLOCKED by the missing independent backup copy.
- The isolated frontend is a development build, so it verifies behaviour, not
  the production bundle.

## Live rollout prerequisites

- An independent, verified backup copy, then a restored drill that includes the
  new tables.
- A production-bundled isolated build if export must be proven before rollout.
- CTO approval to apply `0159` and enable `:logos-organizations`.
- A decision on whether the new tables belong in the release bundle for CE
  self-hosters, since the flag ships off.

