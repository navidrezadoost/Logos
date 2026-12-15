# LOGOS P0-010B1-R1 — Organization Release Qualification and Hardening

**Role:** Senior Full-Stack Engineering Agent reporting to Logos CTO
**CTO decision under test:** Organization slice accepted in isolation; live
rollout blocked.
**Authorization:** isolated hardening, verification and test improvements only.
**Canonical repository:** `/home/navidrezadoost/Documents/Github/Logos`
**Implementation commit:** `280858a169` (`:sparkles: Add Logos organization
creation slice`, 16 files).
**Product:** Genuine Penpot CE 2.19.3, extended by Logos.
**Live runtime (read-only):** Nginx 3449, backend 6060, exporter 6061,
PostgreSQL 5433 (`penpot`), Valkey 6380.
**Isolated runtime:** PostgreSQL 5544 (`penpot_restore`), Valkey 6381,
backend 6070 (flag on), backend 6072 (flag off), web proxy 4477, exporter 6071,
objects `~/.local/state/logos-penpot-native/p0-010b1/iso/objects`. Migration
drill cluster: PostgreSQL 5546 (`penpot_restore`), restored from the P0-010A
recovery point.
**Date:** 2026-11-30.

## Exit status

**LOGOS P0-010B1-R1 RELEASE QUALIFIED — LIVE ROLLOUT PENDING AUTHORIZATION**

Every mandatory technical qualification check passed. Live rollout stays
unauthorized until the operator satisfies the documented prerequisites in
section 12 (an independent recovery point and an explicit go/no-go), and no
feature of this slice is enabled on the live runtime.

## 1. Verification summary

| Area | Result |
| --- | --- |
| Git preflight (commit scope, staged/unstaged separation) | PASS |
| Migration runner idempotency (Case A vs Case B) | PASS |
| Backend contract hardening | PASS |
| Backend focused tests | PASS — 15 tests, 93 assertions, 0 failures |
| Backend regression tests | PASS — 120 tests, 622 assertions, 0 failures |
| Real HTTP authorization matrix | PASS — 36 checks, 0 failures |
| Tracked Organization browser E2E | PASS — 1 test |
| Repo native acceptance suite (isolated build) | PASS — 7 tests |
| Isolated PNG export (structure + decoded content) | PASS |
| Post-migration logical backup / restore drill | PASS |
| UI correctness and accessibility review | PASS |
| Clojure lint / format (`clj-kondo` / `cljfmt`) | NOT RUN (tools absent) |
| ClojureScript compile check | PASS (isolated shadow-cljs build, 0 warnings) |
| Prettier (R1 JS) and `git diff --check` | PASS |
| Independent (off-disk) live backup copy | BLOCKED (no destination) |
| Live migration / deploy | NOT RUN (not authorized) |

## 2. Git preflight

Full detail: `evidence/r1/git-preflight.txt`.

- Branch `logos/ui-aurora-r1d1d2c-file-explorer`, HEAD
  `280858a1698e0e9230aa31ba9d9be6fb9eeaa915`.
- Commit `280858a169` scope confirmed: exactly **16 files**, matching the
  implementation commit listed in the mission.
- Staged architecture documents (CANONICAL_REPOSITORY_RECONCILIATION,
  LOGOS_ACCESS_CONTROL_ADR, LOGOS_BRANCH_VERSION_REVIEW_ADR,
  LOGOS_MIGRATION_IMPACT_REPORT, LOGOS_ORGANIZATION_PROJECT_DOMAIN,
  LOGOS_PRODUCT_DECISION_LEDGER, LOGOS_SOURCE_OF_TRUTH, and
  `docs/reports/p0-008/DOMAIN_IMPLEMENTATION_READINESS.md`) were left in the
  index untouched.
- About two dozen unrelated Aurora/Workspace files (dashboards, workspace
  toolbar, sidebar, design docs, icons) were left staged/unstaged exactly as
  found. The R1 commit is scoped to R1-owned files only (section 13).
- **Isolated build vs live assets.** The live runtime and the isolated runtime
  serve different builds on purpose:
  - live `/js/main.js` `sha256 = 431fa10eb90983b01f90d038504287bdd519cb74811f999d4049a4c4583aa95a`
    (equals the repo build output);
  - isolated `/js/main.js` `sha256 = 1ac4ee0cd2e478da820f3e6cd770d5f93b2db85a0b55126eb3bb3f2aff350027`
    (the R1 UI changes). The isolated server serves exactly the isolated build,
    and the live server was never overwritten.

## 3. Migration runner idempotency

Investigation on the isolated migration cluster (port 5546, database
`penpot_restore`, restored from the P0-010A recovery point). The official
runner was exercised directly, mirroring `app.migrations/apply-migrations!`
(`db/open` + `util.migrations/setup!` + `util.migrations/migrate!`). Script:
`evidence/r1/run-migrations.clj`.

| Step | Result |
| --- | --- |
| Original ledger | 173 entries |
| Apply #1 | `before=173` → `after=174`, `last=["main" "0159-add-logos-organization-tables"]` |
| Apply #2 (full runner again) | `before=174` → `after=174`, clean no-op, no error |
| Schema fingerprint (5544 vs 5546) | identical |
| Legacy row counts | equal except disposable fixtures |

- **Case A (forced re-run of an already-applied step).** `force-register`
  (manual duplicate ledger insert) → `migrations_module_step_key` unique
  violation. `force-sql` (re-execute the 0159 DDL) → `relation
  "logos_organization" already exists`. Both are expected: bookkeeping and DDL
  correctly reject re-application, and the failure did not cross databases.
- **Case B (normal full runner after a successful startup).** Completed with
  no error and no replay, leaving the ledger at 174. **No release-blocking
  defect.** The B1 report's unique-key error is Case A, not normal startup.

## 4. Backend contract hardening

File: `backend/src/app/rpc/commands/logos_organizations.clj`.

- **Post-normalization validation.** `assert-valid-name!` runs after
  `d/normalize-string`, so a whitespace-only name raises a controlled
  `:code :invalid-name` (HTTP 400) instead of reaching the DB
  `NOT NULL` / check constraint.
- **Closed schemas.** Both Create and List schemas are `{:closed true}`.
  Unknown parameters (forged `role`, `owner`, `creator`, `perms`, profile
  identity in List, unknown List parameters) are rejected with
  `:code :params-validation` and no data leak.
- **Bounded inputs.** Name `:max 160`, description `:max 2000`; oversized
  values fail `:params-validation` before the handler.
- **Consistent empty descriptions.** A blank description normalizes to `NULL`
  and is stored as `NULL` (never `""`).
- **Constraint-failure translation.** `find-sql-exception` walks the cause
  chain and `translate-db-error!` maps SQLSTATE `23*` to
  `:code :organization-constraint-violation`; other failures rethrow. No raw
  500 leaks for input problems.
- **Feature flag and identity.** `assert-feature-enabled` denies both RPCs
  while `:logos-organizations` is off; the actor is taken from
  `::rpc/profile-id`, never from the payload.
- **Atomicity.** The organization and its owner membership are inserted in one
  transaction; a failed create persists nothing (verified against real SQL).

Focused tests: `backend/test/backend_tests/rpc_logos_organizations_test.clj`.

| Test | Covers |
| --- | --- |
| `create-organization-assigns-a-single-active-owner` | creation invariant |
| `list-returns-only-the-callers-organizations` | per-caller isolation |
| `reload-returns-the-same-organization` | persistence |
| `unauthenticated-create-and-list-denied` | auth |
| `denied-when-feature-flag-is-off` | flag enforcement |
| `forged-creator-owner-role-and-logo-fields-rejected` | closed schema |
| `invalid-and-oversized-names-rejected` | name validation |
| `blank-descriptions-are-stored-as-null` | empty-description handling |
| `unknown-list-parameters-rejected` | closed List schema |
| `unknown-creator-profile-maps-to-controlled-error` | controlled FK error |
| `membership-failure-rolls-back-the-organization` | atomicity |
| `database-rejects-a-second-active-owner` | owner uniqueness |
| `database-rejects-membership-of-an-unknown-organization` | FK |
| `concurrent-creates-produce-distinct-organizations` | uniqueness |
| `legacy-team-and-project-behaviour-unaffected` | no regression |

Logs: `evidence/r1/backend-focus-r1.log` (15 tests, 93 assertions, 0 failures)
and `evidence/r1/backend-regression-r1.log` (`rpc-team`, `rpc-project`,
`rpc-organization-owner-permissions`, `rpc-nitrate` — 120 tests, 622
assertions, 0 failures).

## 5. Ownership invariants

The two invariants are distinct:

- **At most one active owner per organization.** Proven by the partial unique
  index `logos_organization_member__active_owner__idx`
  (`WHERE role = 'organization-owner' AND membership_status = 'active'`).
  Enforced by the database; a second active owner is rejected.
- **Exactly one active owner per active organization.** Established by the
  atomic create operation, which inserts the organization and its single owner
  membership in one transaction. Verified live: all 12 isolated organizations
  have exactly one active owner (query below).

```sql
select count(*) as orgs,
       count(*) filter (where owners = 1) as with_one_owner
  from (select o.id,
               count(m.*) filter (
                 where m.role = 'organization-owner'
                   and m.membership_status = 'active') as owners
          from logos_organization o
          left join logos_organization_member m on m.organization_id = o.id
         group by o.id) t;
-- 12|12
```

The create path is safe. The index does **not** by itself protect future
membership mutations (transfer, removal, departure). This iteration therefore
exposes **no** ownership-mutation endpoint: the public API can only create an
organization with the server-assigned `organization-owner` role. Forged role,
owner, creator and permission fields are rejected (HTTP matrix below). No
speculative trigger or speculative management endpoint was added.

**Enforceable future contract (design input for P0-010B2, not implemented
here):** owner transfer and owner removal must run as a single transaction that
demotes or removes the current owner and installs the next owner in the same
statement group, so the partial unique index is never transiently violated and
an ownerless active organization is never committed. Until such a reviewed
flow exists, direct membership writes stay out of the public API.

## 6. Real HTTP authorization matrix

Script (tracked): `docs/reports/p0-010/p0-010b1-r1-http-security-matrix.sh`.
It drives the real HTTP/RPC boundary (no direct service calls) against the
isolated origin (4477) and the flag-off backend (6072), and inspects database
effects. Log: `evidence/r1/http-matrix-run.log`; raw captures under
`evidence/r1/http-matrix/`.

Result: **36 checks, 0 failures.**

| Check group | Result |
| --- | --- |
| Unauthenticated Create / List | 401 |
| Authenticated User A creates | 200, server UUID returned |
| A/B list isolation | A sees own org; B does not |
| Forged role / owner / creator / perms (create) | 400 |
| Forged identity (list) | 400, `params-validation`, no org id leak |
| Blank name | 400, `invalid-name` |
| Oversized name / description | 400, `params-validation` |
| Blank description | 200, stored `NULL` |
| Rejected creates persist nothing | 0 rows |
| Disabled membership omitted from List | absent |
| Disabled organization omitted from List | absent |
| Feature off — Create / List | 400, `feature-disabled`, 0 rows |

No cookies or credentials are stored in the report; the script prints only
status codes, controlled error codes and safe UUID summaries.

## 7. Reproducible Organization browser acceptance

The earlier isolated Organization check was an untracked external harness. The
required logic is now in the canonical repository's Playwright structure:

- `frontend/playwright/logos-organizations.config.js`
  (loopback-only; refuses the live 3449 origin unless explicitly allowed;
  protected auth-state contract).
- `frontend/playwright/ui/specs/logos-organizations.spec.js`
  (configurable origin; no hardcoded secrets, cookies or machine paths).
- `frontend/playwright/logos-native-test-paths.js` and
  `frontend/playwright/scripts/logos-auth-state.mjs`
  (env-overridable origin/state; defaults still point at the live runtime).

Coverage: genuine Dashboard and sidebar; flag on vs off (off is checked by
intercepting the versioned `js/config.js`); initial empty state; creation with
server-assigned role; validation errors; keyboard submit and cancel; persisted
server UUID; reload and navigation persistence; second-user isolation;
narrow-viewport responsive layout; browser console and page-error assertions.
The interface uses the Logos `logos_organization` domain and is distinct from
the Nitrate/Enterprise organization integration.

Evidence (`evidence/r1/org-e2e/`): `created-organization.json`,
`invalid-input.json`, `isolation.json` (User A non-empty, User B empty),
`console-errors.json` (no page or console errors). Latest run:
`evidence/r1/org-e2e-rerun.log` — 1 passed. The config refuses non-loopback
origins and port 3449 by default.

## 8. Repo native acceptance suite (isolated build)

Run: `playwright test -c frontend/playwright/logos-native.config.js`, seven
repo-tracked specs, headed, against `http://127.0.0.1:4477`. Log:
`evidence/r1/native-iso-clean.log`.

| Spec | Result |
| --- | --- |
| `logos-native-acceptance.spec.js` | PASS |
| `logos-native-dashboard-cleanup-acceptance.spec.js` | PASS |
| `logos-native-dashboard-hierarchy-acceptance.spec.js` | PASS |
| `logos-native-file-cards-acceptance.spec.js` | PASS |
| `logos-native-overlay-acceptance.spec.js` | PASS |
| `logos-native-project-cards-acceptance.spec.js` | PASS |
| `logos-native-undo-redo-acceptance.spec.js` | PASS |

**7 passed.** The suite covers served-asset hashes, project listing and
breadcrumb, click and keyboard navigation, history back/forward, rename,
Drafts, Workspace open, Board/Rectangle/Text creation, backend save HTTP 200,
reload persistence, PNG export, and browser page/console error checks.

Note on the run location: the suite compares the served assets against the
local build under its own project root, so it must run from the isolated tree
(whose `resources/public` is the R1 build the isolated server serves). The
spec files are byte-identical to the tracked repo specs; only the two
env-configurable helper files differ, and those are also the tracked versions.
Running the same specs from the repo tree against the isolated server fails the
asset-hash check by design, and running them from the repo tree against the
live server is a read-only fallback that was not used (live stays untouched).

## 9. Isolated export qualification

**Root cause of `ResourceRequest timed out`: the isolated exporter's Playwright
browser launch failed.** `PLAYWRIGHT_BROWSERS_PATH` was unset for the isolated
exporter, so it looked in `~/.cache/ms-playwright` instead of
`~/.local/state/logos-penpot-native/playwright-browsers`. Confirmed by
launching without the path (`Executable doesn't exist`); the live exporter
(6061) has the path in its environment.

**Fix:** added `PLAYWRIGHT_BROWSERS_PATH` to the isolated exporter start script
(`iso/start-exporter.sh`) and restarted exporter 6071. The live exporter was
not touched. A production-bundled isolated frontend was considered (mission
preference) but was not required once the real cause was fixed; the isolated
runtime keeps its shadow-cljs build.

**Result (PASS).** The native Workspace save/reopen/PNG-export flow now
completes against the isolated runtime
(`evidence/r1/native-iso-clean/latest-result.json`, `Board.png`):

- backend save: `update-file` HTTP 200 (twice);
- reload persistence: `persistedFrame`, `persistedRectangle`, `persistedLayer`
  all true, `renderedText` restored;
- PNG export verified by content, not just signature: decoded via
  `png-content.mjs`, `347x350`, `1043` bytes, **`distinctColors=2`** (not a
  single-color blank image);
- no page or console errors.

## 10. Post-migration backup and restore drill

Script (tracked):
`docs/reports/p0-010/p0-010b1-r1-post-migration-restore-drill.sh`. Source:
isolated cluster 5546 / `penpot_restore` with migration 0159 already applied.
Log: `evidence/r1/restore-drill.log`; per-step files under
`evidence/r1/restore-drill/`.

| Step | Result |
| --- | --- |
| Source ledger | 174 entries, `last=0159-add-logos-organization-tables` |
| Disposable organization + active owner | created, exactly one active owner |
| Logical backup (`pg_dump -Fc`) + SHA-256 | captured |
| Restore into a **second, independent cluster** (5548) | OK |
| Ledger after restore | identical (174, 0159) |
| Schema fingerprint after restore | identical (check 12, fk 85, idx 173, tbl 61, uniq 56) |
| Legacy row counts after restore | identical (projects 144, files 197, teams 4) |
| Restored organization queryable | yes, `active` / `organization-owner` / `active` |

The verification cluster runs on its own data directory and port, was started
only for the drill, and was stopped after comparison. No recovery point was
deleted. The source cluster was only read (SELECT / `pg_dump`).

## 11. External (off-disk) live backup prerequisite

**BLOCKED — no independent destination exists.**

- `/media/external` exists but is an empty, root-owned directory; `/mnt` is
  empty; `/run/media` is empty. There is no `/media/$USER` or
  `/run/media/$USER` mount.
- The machine has a single data device: `nvme0n1` → `nvme0n1p2` mounted at `/`
  (929G, 36% used). There is no second disk, no off-host target and no
  configured transfer target.

A different directory on the same filesystem is not independent storage, so no
external copy was attempted. No private backup was uploaded anywhere. Live
rollout therefore stays unauthorized, and a fresh recovery point is required
immediately before any subsequently authorized live migration.

## 12. UI correctness and accessibility

File: `frontend/src/app/main/ui/dashboard/organizations.cljs`.

- Role is rendered from the server value (`organization-owner` →
  Owner, `organization-admin` → Admin, `organization-member` → Member) instead
  of always showing "Owner"; the two new labels were added to
  `frontend/translations/en.po`.
- Subscriptions are disposed on unmount (`epoch*` / `load-sub*` / `create-sub*`
  atoms + `dispose!`), and stale asynchronous responses are ignored via the
  epoch guard.
- Duplicate submissions are blocked while a create is pending.
- Focus returns to the trigger on cancel and on success.
- The form exposes `aria-invalid` and `aria-describedby` bound to the
  `#organization-form-error` node.
- Error, loading, retry and empty states are translated and consistent.
- Narrow-layout behavior is checked by the tracked E2E spec (screenshot at a
  narrow viewport).

No dashboard redesign and no unrelated Aurora file was changed. The isolated
CLJS build compiled the component with 0 warnings
(`evidence/r1/iso-build-main.log`: 1201 files, 7 compiled, 0 warnings).

## 13. Data and infrastructure preservation

| Store | Before (task start) | After | Note |
| --- | --- | --- | --- |
| Live 5433 `penpot` — projects / files / teams | 147 / 201 / 4 | 147 / 201 / 4 | unchanged |
| Live 5433 — migration ledger | 173 | 173 | 0159 not applied |
| Live 5433 — `logos_organization*` tables | 0 | 0 | feature absent on live |
| Isolated 5544 — projects / files / teams | 153 / 209 / 4 | 161 / 220 / 4 | +8 projects, +11 files = disposable test fixtures |
| Isolated 5544 — organizations / members | 0 | 12 / 12 | disposable, all with one active owner |
| Isolated 5544 — migration ledger | 174 | 174 | unchanged during R1 |

Running services were not restarted except the isolated exporter 6071 (needed
for the export root cause). PostgreSQL, Valkey, Nginx, the live backend and the
live exporter were never restarted or redirected. The renderer/WASM was not
rebuilt. Live frontend assets were not overwritten. No disposable test project
or organization, and no recovery point, was deleted.

## 14. Code quality

- `git diff --check` and `git diff --cached --check`: clean (exit 0).
- Prettier: R1 JS files pass the repository `check-fmt:js` style
  (`playwright/logos-native-test-paths.js`,
  `playwright/logos-organizations.config.js`,
  `playwright/ui/specs/logos-organizations.spec.js`,
  `playwright/scripts/logos-auth-state.mjs`).
- ClojureScript compile: isolated `shadow-cljs compile main` completed with
  0 warnings; style/translation builds (`build-css.mjs`, `build-tr.mjs`) OK.
- SCSS: the R1 change touches no stylesheet, so no SCSS check applies to R1
  files; unrelated Aurora SCSS was left alone.
- Clojure lint/format: **NOT RUN.** `clj-kondo` and `cljfmt` are not installed
  in this environment (`which` returns nothing; the frontend binaries are not
  present). Documented alternative: the focused and regression test runs
  loaded and exercised the namespace on the real classpath, and the isolated
  build compiled the code. No unrelated tooling was substituted.

## 15. Changed files (R1-owned)

| File | Change |
| --- | --- |
| `backend/src/app/rpc/commands/logos_organizations.clj` | post-normalization validation, closed schemas, cause-chain constraint translation |
| `backend/test/backend_tests/rpc_logos_organizations_test.clj` | contract and atomicity regression tests |
| `frontend/src/app/main/ui/dashboard/organizations.cljs` | server role, cleanup, stale-guard, duplicate guard, focus and a11y |
| `frontend/translations/en.po` | `logos.organizations.admin` / `.member` labels |
| `frontend/playwright/logos-native-test-paths.js` | env-overridable origin/state, prettier-clean |
| `frontend/playwright/scripts/logos-auth-state.mjs` | env/`--origin`/`--state` support, loopback guard, single-step login |
| `frontend/playwright/logos-organizations.config.js` | new tracked Organization suite config |
| `frontend/playwright/ui/specs/logos-organizations.spec.js` | new tracked Organization E2E spec |
| `docs/reports/p0-010/p0-010b1-r1-http-security-matrix.sh` | new tracked HTTP authorization matrix |
| `docs/reports/p0-010/p0-010b1-r1-post-migration-restore-drill.sh` | new tracked post-migration restore drill |
| `docs/reports/p0-010/P0-010B1-R1-RELEASE-QUALIFICATION.md` | this report |

Files deliberately **not** staged: the pre-existing staged architecture
documents, and the unrelated unstaged Aurora/Workspace changes
(`top_toolbar.cljs`, `sidebar.cljs`, `drawing.cljs`, dashboard SCSS, icons,
`WorkspacePage.js`, `toolbar.spec.js`, design docs). Inside `en.po`, only the
two `logos.organizations.*` hunks are staged; the unrelated `workspace.toolbar.*`
hunks are left unstaged.

## 16. Remaining gaps and classifications

| Item | Classification | Note |
| --- | --- | --- |
| Independent off-disk live backup copy | BLOCKED | no second device / off-host target (section 11) |
| Fresh recovery point before live migration | NOT RUN | required before any authorized live migration |
| Live migration 0159 / live deploy | NOT RUN | not authorized |
| Clojure lint / format | NOT RUN | `clj-kondo` / `cljfmt` absent; alternative checks run |
| Owner transfer / removal flow | NOT IMPLEMENTED | future reviewed design; public API blocks direct writes |
| Unauthorized-access HTTP checks | PASS | executed in the HTTP matrix (section 6) |
| Organization / project / team relationship | NOT IN SLICE | no Organization-to-Project link in this iteration |

## 17. Git and commit information

- R1-owned files are committed as one commit whose subject is
  `:bug: Qualify and harden the Logos organization slice`, validated by
  `./scripts/check-commit` (exit 0, body wrapped ≤80 chars). The commit is the
  HEAD of branch `logos/ui-aurora-r1d1d2c-file-explorer` at the end of this
  turn.
- The commit does **not** include the pre-existing staged architecture
  documents or any unrelated Aurora change. `git add .`, `git reset --hard`,
  `git clean` and broad formatting were not used.
- Nothing was pushed; the operator pushes from their own shell.

No P0-010B2 work was started. This report ends the P0-010B1-R1 turn.
