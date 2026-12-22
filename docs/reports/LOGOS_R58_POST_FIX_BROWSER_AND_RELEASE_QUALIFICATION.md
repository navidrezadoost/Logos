# LOGOS R58 — Post-Fix Browser and Release Qualification

**Date:** 2026-12-22
**Branch:** `development`
**Starting SHA:** `f433599ec37fd0f3dc4dc8bed0d87bb00104cc41`
**Final local SHA:** `744314e5891760d9c4023a4c2884e076aa11bacd`
**Last cached remote SHA:** `01509b333175b00b941a61abe7e55ea21baf1f72`

## Result

**R58 status: PARTIAL.** The R57 source correction is locally validated by the
focused backend suites and passes the source security review. Browser acceptance,
the full shared Backend gate, and the official WASM build remain blocked by
external prerequisites. This report does not claim Hosted CI qualification.

Historical classifications:

- **R46 Backend Qualification:** PASS — historical baseline.
- **R57 File Creation Fix:** PARTIAL before this run.
- **R58 Local Technical Qualification:** PARTIAL.
- **R58 Publication Preflight:** NO-GO.
- **Hosted CI for the unpublished HEAD:** PENDING.
- **Issue #150:** PARTIAL / NO-GO.
- **Team-derived runtime:** DISABLED.
- **Nitrate licensing:** UNRESOLVED.
- **Issue #151:** NOT STARTED.

## Git and remote evidence

- `git branch --show-current`: `development` — **PASS**.
- `git rev-parse HEAD`: `f433599ec37fd0f3dc4dc8bed0d87bb00104cc41` — **PASS**.
- Working tree before this report: only the historical untracked
  `docs/reports/LOGOS_R33_HOSTED_BACKEND_CI_VERIFICATION.md` — **PASS**; it was
  preserved and not staged.
- `git fetch origin development`: **BLOCKED**. GitHub returned
  `Recv failure: Connection reset by peer`.
- Cached `origin/development` remains `01509b333175b00b941a61abe7e55ea21baf1f72`.
  `git merge-base --is-ancestor origin/development HEAD` returned 0 against that
  cached reference. This is not fresh remote evidence.
- The unpublished chain contains the existing R43–R57 commits; no new commit was
  created by this qualification run.
- `scripts/check-commit --commit <sha>` returned 0 for every outgoing commit
  against the cached reference. No push or remote mutation was performed.

## R57 source security review

**PASS.** `create-file` calls
`projects/check-edition-permissions!` before reading Team metadata
(`backend/src/app/rpc/commands/files_create.clj:89-94`). The new lookup accepts
only `project-id`; it does not accept a caller-supplied Team ID, and it joins the
Project's authoritative `project.team_id` to the native Team
(`backend/src/app/rpc/commands/teams.clj:318-338`). Deleted Projects and deleted
backing Teams are excluded. The returned Team is used for feature and quota
resolution only. No Team membership, Project grant, grant administration or Main
Merge authority is created by this path.

The existing permission check remains responsible for direct Project grant
precedence, governance access, revocation and cross-Organization isolation. The
new regression covers governance-only Owner and Admin file creation at
`backend/test/backend_tests/rpc_organization_project_http_test.clj:3629-3634`.

## Isolated browser environment

**BLOCKED before acceptance execution.** A new R58-only disposable environment
was created and then cleaned up after the run:

- PostgreSQL 18 database `logos_r58_browser`, role `r58_browser`.
- Valkey 9 logical database 3.
- Backend source checkout mounted into `r58-backend`, loopback port 16058.
- Separate filesystem object storage under `/tmp/logos-r58-assets`.
- Frontend assets served through a loopback proxy on port 3456.
- Chrome was available through the repository Playwright dependency.
- The official development image reported pinned Emscripten 4.0.6.

The supported registration flow returned `nitrate-unavailable` for every seeded
identity because the required Nitrate service was unavailable. No browser role
scenario is marked PASS from this run. Historical R56 browser evidence remains
valid for its own source and environment, but it does not prove the R57 source
fix.

## Browser role matrix

| Scenario | R58 result | Evidence |
|---|---|---|
| Direct Project Owner/Admin creates a File | BLOCKED | Identity seed stopped at Nitrate. |
| Direct Project Editor creates a File | BLOCKED | Identity seed stopped at Nitrate. |
| Governance-only Organization Owner | BLOCKED | Identity seed stopped at Nitrate. |
| Governance-only Organization Admin | BLOCKED | Identity seed stopped at Nitrate. |
| Direct Project Viewer | BLOCKED | Identity seed stopped at Nitrate. |
| Owner with Direct Viewer | BLOCKED | Identity seed stopped at Nitrate. |
| Admin with Direct Viewer | BLOCKED | Identity seed stopped at Nitrate. |
| Ordinary Organization Member | BLOCKED | Identity seed stopped at Nitrate. |
| Revoked grantee | BLOCKED | Identity seed stopped at Nitrate. |
| Cross-Organization outsider | BLOCKED | Identity seed stopped at Nitrate. |
| Visible UI creation control | NOT TESTED | No valid browser session was available. |
| Branch, Review and real-content Main Merge | NOT TESTED | No valid browser session was available. |

## Backend qualification

Focused tests ran against fresh disposable services and the R57 source:

| Gate | Command/result | Status |
|---|---|---|
| Organization Project HTTP | `48 tests, 659 assertions, 0 failures`, exit 0; PostgreSQL 18, Valkey DB 4 | PASS |
| Permission precedence | `10 tests, 51 assertions, 0 failures`, exit 0 | PASS |
| Branch Review HTTP | `5 tests, 80 assertions, 0 failures`, exit 0 | PASS |
| P0011B disposable authorization | `4 tests, 81 assertions, 0 failures`, exit 0; PostgreSQL 18, Valkey DB 14 | PASS |
| Native standalone | `17 tests, 120 assertions, 0 failures`, exit 0; disposable `penpot_r58qa1` | PASS |
| Full shared suite | exit 1; run stopped with `ConnectException: Connection refused` after the shared run began | BLOCKED |

The first shared-suite rerun also exposed a missing ImageMagick path in the
container; adding `/opt/imagick/bin` removed that infrastructure error, but the
suite still stopped on an external connection refusal. No assertion was weakened
and no namespace was excluded beyond the committed P0011B and P014A isolated
namespaces.

The P0011B and P014A guards rejected missing or mismatched opt-in/target values
before fixture execution. The successful runs used explicit disposable database
and Valkey identities.

## Frontend and tooling

- JavaScript formatting: **PASS** (`pnpm run check-fmt:js`).
- SCSS formatting: **PASS** (`pnpm run check-fmt:scss`).
- JavaScript lint: **PASS** (repository script is an explicit no-op).
- SCSS lint: **PASS**.
- SCSS token tests: **PASS**, 1 test.
- CSS distribution tests: **PASS**, 18 tests.
- ClojureScript lint: **PASS** with 0 errors and 12 existing warnings.
- ClojureScript formatting: **FAIL** on five pre-existing files unrelated to R57.
- Official WASM build with image-pinned Emscripten 4.0.6: **BLOCKED**. The build
  could not download the pinned Rust 1.91.0 toolchain because network access timed
  out.
- Native Playwright browser acceptance: **BLOCKED** by Nitrate identity seeding.

## Publication preflight

The proposed human-only sequence is not executed:

```bash
cd /home/navidrezadoost/Documents/Github/logos-development-canonical
git fetch origin development
git branch --show-current
git rev-parse HEAD
git rev-parse origin/development
git merge-base --is-ancestor origin/development HEAD
git diff --check origin/development...HEAD
git log --oneline origin/development..HEAD
git push origin development
git ls-remote origin refs/heads/development
```

Publication remains **NO-GO** until a human operator obtains fresh remote
verification, reviews the complete outgoing chain, resolves the blocked full
shared suite, and obtains a valid source-backed browser qualification or accepts
the explicit Nitrate blocker. Hosted CI must be evaluated only after publication
of the exact SHA.

## Remaining blockers and next phase

1. Restore a licensed or approved disposable Nitrate service for browser identity
   seeding; do not bypass Nitrate checks.
2. Rerun the complete browser role matrix, persistence checks and real-content
   Branch/Review/Main Merge flow on the R58 source.
3. Diagnose the full shared-suite connection refusal on the official CI-equivalent
   topology.
4. Resolve the five unrelated frontend formatting findings or document their
   owner before the frontend gate is called clean.
5. Provide network access or a preloaded Rust 1.91.0 toolchain for the official
   Emscripten 4.0.6 WASM build.
6. Repeat fresh remote fetch and human publication preflight before any push.

No application, workflow, migration or permission-policy change was made under
R58. The historical untracked R33 report remains untracked.
