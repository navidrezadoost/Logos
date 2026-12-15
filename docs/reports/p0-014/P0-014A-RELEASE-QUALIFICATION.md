# P0-014A Phase 1 Release Qualification

**Status: COMPLETE — ISOLATED QUALIFICATION PASSED; LIVE ACTIVATION NO-GO**

No Live database, credentials, feature flag, migration, deployment, backup,
or remote was accessed or changed. This qualification does not authorize Live
activation.

## Candidate identity

- Documentation HEAD: `f22cba6ac888ab465d7bac9ef99b5c4dc959c23f`.
- Parent implementation: `d08660edcfddaf64f2613502049536bf090893cb`.
- Implementation parent: `1b9fae7f4974dbfbd572725796c7b2b1f9a540e6`.
- Both P0-013D commits pass `./scripts/check-commit -c <commit>`.
- This qualification adds the isolated HTTP fixture correction, a guarded
  populated migration rehearsal script, and this report. It adds no product
  code or migration.
- The Git index was clean before this work. Pre-existing unrelated Aurora
  and architecture edits remain outside the qualification change set.
- Migration registry: 180 main steps, from `0001-add-extensions` through
  `0165-add-logos-branch-review-merge`. No duplicate `(module, step)` rows.
- Runtime versions: PostgreSQL 18.6, Valkey 8.1.10, OpenJDK 21.0.12.1,
  Clojure CLI 1.12.5.1664, Node v24.13.1, clj-kondo v2026.10.20, and
  cljfmt 0.16.6.
- The four Logos flags remain absent from default flags. No runtime serving
  traffic was left running by this qualification.

The existing isolated PostgreSQL and Valkey containers were retained. The
first rehearsal database, `penpot_p014a_migration`, contains only partial
synthetic rows left by an earlier failed fixture attempt (3 profiles, 3
teams, 4 projects, and no files or revisions). The script refused to reuse
that non-empty database. It was preserved without cleanup. The successful
rehearsal used a second, explicitly named database,
`penpot_p014a_migration_r2`, on the same isolated PostgreSQL 18.6 container.

## Populated legacy migration rehearsal

The isolated fixture began at the schema immediately before migration 0159:
173 migration rows, with latest step 0158. It used synthetic data only:
three profiles, default and shared Teams, multiple Projects, three Files,
owner and editor grants, one shared library and file-library link, one media
object and File media reference, a native snapshot and revision, and a
soft-deleted File. No Live data was read or copied.

The application's migration runner applied 0159 through 0165 in order. The
final main ledger had 180 rows. Each of 0159–0165 appeared once, and the
registry contained no duplicate steps. The inventory found six new-domain
tables with validated constraints: Organization (12), Organization member
(13), Branch (19), Branch merge (26), Branch review (33), and Review event
(9). There were no unvalidated `logos_*` constraints. All new-domain data
tables remained empty, and no legacy File was assigned a Branch lineage.

Before/after evidence from the harness:

| Measure | Before | After |
| --- | ---: | ---: |
| Profiles | 3 | 3 |
| Teams | 3 | 3 |
| Team memberships | 3 | 3 |
| Projects | 4 | 4 |
| Project grants | 5 | 5 |
| Files | 3 | 3 |
| File grants | 4 | 4 |
| File data rows | 8 | 8 |
| File revisions | 2 | 2 |
| Library links | 1 | 1 |
| File media references | 1 | 1 |

All three File content digests, File IDs, revision IDs, revision labels and
Project grant rows matched exactly before and after migration. The owner
could read and edit the legacy File after migration; the edit advanced its
native revision from 1 to 2. An ungranted outsider received the existing
not-found result. The prior snapshot remained present. The soft-deleted File
remained unchanged. No legacy File received a Branch row; the owner read and
edited the primary legacy File through the native standalone path.

Reproduction uses the guarded script
`backend/scripts/p014a-legacy-migration-rehearsal.clj`. It requires the exact
loopback database, Valkey DB 13, an explicit opt-in variable, PostgreSQL 18,
and either a blank database or the known empty pre-0159 schema. It does not
clear pre-existing application data. It drops only the empty compatibility
shim table that it creates temporarily for legacy fixture setup. Full
before/after evidence is in
`/tmp/p014a-tools/legacy-rehearsal-r2.log` on the qualification host.

The runner was invoked from `backend/` with:

```sh
PENPOT_P014A_MIGRATION_ENABLE=1 \
PENPOT_P014A_MIGRATION_DATABASE_URI=postgresql://127.0.0.1:5544/penpot_p014a_migration_r2 \
PENPOT_P014A_MIGRATION_DATABASE_USERNAME=navidrezadoost \
PENPOT_P014A_MIGRATION_DATABASE_PASSWORD= \
PENPOT_P014A_MIGRATION_REDIS_URI=redis://127.0.0.1:6388/13 \
PENPOT_FLAGS=enable-backend-asserts \
clojure -M:dev -e '(do (load-file "scripts/p014a-legacy-migration-rehearsal.clj") (p014a-legacy-migration-rehearsal/-main))'
```

## HTTP acceptance fixture

`backend/test/backend_tests/rpc_organization_project_http_test.clj` no longer
assumes the old database, migration count, data directory, Redis port, or HTTP
port. It requires an explicit opt-in and exact dedicated loopback database,
Valkey DB, and port range. It validates the database name and PostgreSQL
version before starting the runtime, rejects unknown migration steps, uses
unique temporary File storage, and limits fixture reset to the designated
test database. Existing authorization assertions remain in place.

Run on the qualification host with the explicit isolated settings:

```sh
PENPOT_P014A_HTTP_ENABLE=1 \
PENPOT_P014A_HTTP_DATABASE_URI=postgresql://127.0.0.1:5544/penpot_p014a_org_http \
PENPOT_P014A_HTTP_DATABASE_USERNAME=navidrezadoost \
PENPOT_P014A_HTTP_DATABASE_PASSWORD= \
PENPOT_P014A_HTTP_REDIS_URI=redis://127.0.0.1:6388/15 \
PENPOT_P014A_HTTP_PORT=34532 \
PENPOT_FLAGS=enable-backend-asserts \
clojure -M:dev:test --focus backend-tests.rpc-organization-project-http-test
```

Result: **25 tests, 344 assertions, 0 failures**. The suite retained its
authorization and revocation checks, including real HTTP and WebSocket
requests. Its WebSocket handshake check now accepts the native `presence`
event as well as `join-file`, avoiding an ordering race while still proving
that the authorized peer receives the subsequent File event and a revoked
peer does not.

## Static analysis and formatting

The cached repository development image was used; its pinned tools match the
repository toolchain. Command:

```sh
docker run --rm -v "$PWD:/work" -w /work penpotapp/devenv:latest \
  clj-kondo --fail-level error --config-dir .clj-kondo --lint \
  $(cat /tmp/p014a-tools/logos-source-files.txt) \
  backend/scripts/p014a-legacy-migration-rehearsal.clj \
  backend/test/backend_tests/rpc_organization_project_http_test.clj
```

Exit code: **0**. There were **0 errors and 5 warnings**. The warnings are:

- An unused `project` binding in `management.clj`; its binding predates the
  Logos permission check and is unchanged by this qualification.
- Three dynamic translation-key warnings in Branch/Review UI, from the
  accepted Logos UI implementation.
- One single-operand `and` warning in the existing Review history UI.

No new release-blocking finding was identified. `cljfmt 0.16.6` passed on
the changed Clojure files. `git diff --check` passed. The existing P0-013D
frontend compile result remains applicable because this task changes no
frontend source: 1,202 files compiled with 0 warnings.

## Relevant acceptance and baseline classification

The HTTP suite and populated migration rehearsal above passed. P0-013D
acceptance remains applicable to unchanged product code: focused Branch,
Review, protected Main, native File, Team, storage and HTTP suites passed.
Its report records 18 Browser tests with no failures or skips and a focused
100-test/641-assertion protection and merge group, as well as the broader
directly affected suite results. See
`docs/reports/p0-013/P0-013D-GOVERNANCE-HARDENING.md` for its suite breakdown.

Two known failures were rerun in the isolated current candidate environment:

| Test | Current result | Baseline | Impact and disposition |
| --- | --- | --- | --- |
| `rpc-project-test/test-deletion` | 1 test, 13 assertions, 1 failure: follow-up file listing gets `:not-found` for a deleted Project | Reproduces on detached accepted baseline `1b9fae7f49` | Existing Project deletion test failure; it does not exercise Organization, Branch, Review, or protected Main behavior. Track as upstream test debt; not an activation blocker after the focused authorization suites pass. |
| `rpc-management-test/clone-template` | 1 test, 4 assertions, 2 failures: expected 5 SSE events and `:end`; got 1 `:error` event | Reproduces on detached accepted baseline `1b9fae7f49` | Existing template-clone stream failure; outside the Logos flows. Track as upstream test debt; not an activation blocker after the focused authorization suites pass. |

Both were run alone because the shared test harness resets a common database
between tests. The same isolated PostgreSQL and Valkey versions were used.
The two current test commands used the same isolated settings below, with
the focus set to the named namespace:

```sh
PENPOT_FLAGS=enable-backend-asserts \
PENPOT_TEST_DATABASE_URI=postgresql://127.0.0.1:5544/penpot_p014a_tests \
PENPOT_TEST_DATABASE_USERNAME=navidrezadoost \
PENPOT_TEST_DATABASE_PASSWORD= \
PENPOT_TEST_REDIS_URI=redis://127.0.0.1:6388/12 \
clojure -M:dev:test --focus backend-tests.rpc-project-test

PENPOT_FLAGS=enable-backend-asserts \
PENPOT_TEST_DATABASE_URI=postgresql://127.0.0.1:5544/penpot_p014a_tests \
PENPOT_TEST_DATABASE_USERNAME=navidrezadoost \
PENPOT_TEST_DATABASE_PASSWORD= \
PENPOT_TEST_REDIS_URI=redis://127.0.0.1:6388/12 \
clojure -M:dev:test --focus backend-tests.rpc-management-test
```

The detailed current output is retained in `/tmp/p014a-tools/` on the
qualification host.

## Feature gates and dependencies

Migrations 0159–0165 are additive prerequisites for the relevant domain
surfaces. Apply and verify all seven in registry order before enabling any
related flag. The flags are optional and absent from defaults.

| Flag | Server dependencies and disabled behavior | Frontend behavior |
| --- | --- | --- |
| `:logos-organizations` | Requires migration 0159. Organization RPCs fail closed while off. Organization Project operations also require this flag. | Organization dashboard entry and Organization data surface remain hidden or unavailable. |
| `:logos-organization-projects` | Requires 0159–0160 and `:logos-organizations`. Project listing, creation, and scope-aware access checks fail closed unless both flags are on. Explicit Project grants remain distinct from Organization membership. | Organization Project list/create surface is unavailable unless both flags are enabled. |
| `:logos-branches` | Requires 0159–0162. Branch RPCs fail closed while off. Project/File authorization still enforces Organization status and direct grants. Protected Main is determined from persisted Branch metadata and remains protected while this flag is off. | Branch selector, creation, preview, and ordinary merge controls are unavailable. |
| `:logos-branch-reviews` | Requires `:logos-branches` and migrations through 0165. Review RPCs fail closed unless both Branch and Review flags are enabled. Approved Main merge rechecks the review, permissions, and current preview context. | Review and approved Main merge actions are unavailable while off. |

Safe staged activation should enable Organizations before Organization
Projects, and Branches before Reviews, after migrations are verified. Keep
the Project flag off until every Project/File, asset, media, export, sharing,
and subscription route is on the scope-aware permission path. Turning flags
off gates feature RPCs but does not remove persisted Organization/Branch
data, revoke grants, undo revisions, or unprotect Main. Do not use flag
disable as a data rollback. Preserve the database and use the approved
application recovery path; never add a direct-write bypass for protected
Main.

Emergency recovery concept: stop new feature traffic, leave persistent
records and schema intact, disable the relevant feature gates, preserve logs,
and restore service from the qualified application/database recovery process
after review. Main protection stays enforced during this process.

## Release risk register

| Severity | Risk | Owner / action | Activation effect |
| --- | --- | --- | --- |
| **Blocker** | P0-010B3 has not passed fresh normal login and browser acceptance with two authorized Live test users. Earlier credentials returned `wrong-credentials`; the in-app browser returned `ERR_BLOCKED_BY_CLIENT`. | Operator supplies valid normal-login test identities or authorizes an existing test account; use a trusted host browser. Repeat only the focused acceptance. | **No-go** until verified. A prior session is not fresh-login evidence. |
| **High** | Organization Project routing spans many native content and auxiliary endpoints. | Backend owner: keep `:logos-organization-projects` off until route coverage and current focused acceptance remain complete. | No Organization Project activation before the feature gate review. |
| **High** | Merge comparison is conservative for unsupported structures, and some complex three-Branch integration bases are explicitly blocked. | Branch owner: retain server-side blocked results; future work must establish a safe base before broadening automatic merge. | No bypass or fallback to a guessed fork snapshot. |
| **Medium** | Durable merge checkpoints and review/merge audit rows grow with use. | Operations owner: monitor row and retained snapshot growth; define retention only with an audited recovery-safe policy. | Does not block initial controlled activation; no pruning policy is qualified here. |
| **Medium** | Disabling flags does not reverse schema or governed data and does not make protected Main writable. | Release operator: treat feature-off as traffic gating, not rollback; use the documented recovery process. | Requires an explicit rollback plan before activation. |
| **Low** | The two baseline test failures above remain. | Upstream test owners: repair or retain a documented waiver with the same impact boundary. | Not a Logos blocker; continue targeted suites. |
| **Low** | Five non-failing clj-kondo warnings remain. | Logos UI owner: add static translation declarations or simplify the existing expression when next touching those lines. | Not a release blocker; no new errors. |
| **Medium** | The rehearsal uses a deterministic synthetic legacy fixture, not sanitized customer data. | Database owner: evaluate any site-specific custom schema or data before a real migration window. | Qualifies native legacy relationships, not every external customization. |

## Recommendation

**Isolated Phase 1 release qualification: GO. Live activation: NO-GO pending
the P0-010B3 fresh-login and trusted-browser acceptance.** This is a later
operator decision. This report and its local commit do not grant activation,
deployment, or migration authority.

## Qualification artifacts and closeout

- HTTP test output: `/tmp/p014a-tools/org-http-test.log`.
- Populated migration output: `/tmp/p014a-tools/legacy-rehearsal-r2.log`.
- Pinned linter output: `/tmp/p014a-tools/clj-kondo-release.log`.
- Formatter output: `/tmp/p014a-tools/cljfmt-release.log`.
- Current baseline test output: `/tmp/p014a-tools/baseline-project-test.log` and
  `/tmp/p014a-tools/baseline-management-test.log`.
- The first populated fixture database was preserved. The successful database
  and existing PostgreSQL/Valkey containers remain isolated on loopback.
- No migration, runtime, flag, or data change was made outside those named
  isolated databases. No push was performed.
