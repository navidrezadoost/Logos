# LOGOS R59 — Reproducible Runtime and Browser Qualification

**Date:** 2026-12-22
**Branch:** `development`
**Starting SHA:** `744314e5891760d9c4023a4c2884e076aa11bacd`
**Current local SHA before this report:** `744314e5891760d9c4023a4c2884e076aa11bacd`
**Final local SHA after the R59 documentation commits:** `48a2c936a9e4ef3acd2f7f3cae26c5c23973fb9c`
**Outgoing commits from cached remote at finalization:** `20`
**Last cached remote SHA:** `01509b333175b00b941a61abe7e55ea21baf1f72`

## Result

**R59 status: PARTIAL.** The source-backed browser flow now passes in a fresh
isolated environment, and the previous Nitrate failure has a reproducible
configuration cause. Full shared Backend qualification, fresh remote
verification and the official WASM build remain open. No Hosted CI result is
claimed for the unpublished chain.

Historical and governance status remains:

- **R46 Backend Qualification:** PASS — historical baseline.
- **R57 source correction:** PASS — focused regression evidence remains valid.
- **R58:** PARTIAL — browser and full shared suite were blocked.
- **R59 browser runtime:** PASS — local source-backed role and content flow.
- **R59 full shared Backend:** PASS — 1972 tests, 10526 assertions, 0 failures.
- **R59 WASM:** BLOCKED — pinned Rust 1.91.0 is unavailable in the image and network.
- **Issue #150:** PARTIAL / NO-GO.
- **Team-derived runtime:** DISABLED.
- **Nitrate licensing:** UNRESOLVED for Admin Console-enabled deployments.
- **Issue #151:** NOT STARTED.

## Git and remote evidence

- `git branch --show-current`: `development` — PASS.
- `git rev-parse HEAD` before the R59 report: `744314e5891760d9c4023a4c2884e076aa11bacd` — PASS.
- The historical untracked R33 report remains untracked and was not staged.
- `git fetch origin development`: BLOCKED with `Recv failure: Connection reset by peer`.
- Cached `origin/development` remains `01509b333175b00b941a61abe7e55ea21baf1f72`.
  It is not fresh remote evidence.
- The cached reference is an ancestor of the local HEAD. This does not authorize
  publication.
- The R59 execution point had 18 commits after the cached reference; the two
  R59 documentation commits bring the final unpublished chain to 20 commits.
  All 20 commits pass `scripts/check-commit`.

## Nitrate discrepancy and correction

R58 supplied `disable-nitrate` to the Backend, but that token is not the gate
that controls profile enrichment. R51 records that the Admin Console feature
causes `get-profile` to call Nitrate, while the supported local independent
mode uses `disable-admin-console`. R58's Backend therefore still attempted the
Nitrate call and returned `nitrate-unavailable` during registration.

R59 started a fresh Backend with both `disable-admin-console` and
`disable-email-verification`. The supported registration path then returned
active profiles and browser login sessions without bypassing an authorization
check or fabricating a license. The frontend proxy supplied the same
`disable-admin-console` flag. This is a test-environment correction only; the
licensed Admin Console path remains unresolved.

## Browser acceptance evidence

Environment:

- Fresh PostgreSQL 18 disposable database `logos_r59_browser`.
- Fresh Valkey 9 on logical database 4.
- Backend source mounted at the R59 checkout and served on loopback port 16059.
- Frontend resources served through a local proxy on port 3459.
- Backend flags included `disable-admin-console` and
  `disable-email-verification`.
- No production, staging or persistent database was used.

The following scenarios were executed in real headless Chrome sessions against
the R57 source correction:

| Scenario | Result | Evidence |
|---|---|---|
| Registration and login for seeded identities | PASS | Eight identities returned active profiles and logged in. |
| Direct Project Owner file creation | PASS | `create-file` returned 200 and persisted the File. |
| Governance-only Organization Admin file creation | PASS | `create-file` returned 200 after the R57 backing-Team fix. |
| Direct Viewer write denial | PASS | `create-file` returned 404. |
| Owner/Admin with Direct Viewer precedence | PASS | File read remained available while write stayed denied. |
| Ordinary member and external outsider | PASS | Project reads and writes returned 404. |
| Revoked direct grant | PASS | Project read and write returned 404 after revocation. |
| Branch creation in Chrome | PASS | A real `r59-content` Branch was created. |
| Review request and direct reviewer assignment | PASS | Owner requested and assigned the review. |
| Review approval | PASS | Direct Project Admin approved the request. |
| Main Merge with content | PASS | Rectangle content merged; Main advanced to `revn=1`. |
| Post-merge content read | PASS | `get-file` returned the merged Rectangle payload. |

The UI displayed the Branch Review controls and completed the state
transitions. This local evidence does not replace Hosted CI or licensed Nitrate
validation.

## Backend validation

Previously validated R58 focused suites remain source-backed and disposable:

- Organization Project HTTP: **48 tests, 659 assertions, 0 failures**.
- Permission precedence: **10 tests, 51 assertions, 0 failures**.
- Branch Review HTTP: **5 tests, 80 assertions, 0 failures**.
- Native standalone compatibility: **17 tests, 120 assertions, 0 failures**.

R59 independently reran the P0011B disposable authorization suite with
PostgreSQL 18 and Valkey DB 14:

- **4 tests, 81 assertions, 0 failures, exit 0**.

The full shared suite was launched with the committed exclusions for P0011B and
P014A, PostgreSQL CI-equivalent database name `penpot_ci_qa1`, Valkey DB 5,
`PENPOT_TEST_DATABASE_DISPOSABLE=true` and
`PENPOT_QA_ALLOW_DESTRUCTIVE_RESET=true`. The valid CI-equivalent run
completed with **1972 tests, 10526 assertions, 0 failures, exit 0**. An earlier local attempt failed closed before test
execution because it omitted the committed P016/P013C target variables; that
was corrected without weakening any guard.

## Frontend and WASM checks

- JavaScript formatting: PASS (`pnpm run check-fmt:js`).
- SCSS formatting: PASS (`pnpm run check-fmt:scss`).
- SCSS lint: PASS (`pnpm run lint:scss`).
- SCSS token tests: PASS, 1 test.
- CSS distribution tests: PASS, 18 tests.
- JavaScript lint: PASS; repository script is an explicit no-op.
- ClojureScript lint: PASS with 0 errors and 12 existing warnings using the
  pinned development image's `clj-kondo`.
- ClojureScript formatting: FAIL on five unrelated pre-existing files:
  `frontend/src/app/main/ui/dashboard/projects.cljs`,
  `frontend/src/app/main/ui/dashboard/organizations.cljs`,
  `frontend/src/app/main/ui/dashboard/placeholder.cljs`,
  `frontend/src/app/main/ui/dashboard/deleted.cljs`, and
  `frontend/src/app/main/data/workspace/drawing/polygon.cljs`.
- WASM build: BLOCKED. The image contains only Rust
  `1.99.0-x86_64-unknown-linux-gnu`; `render-wasm/build frontend` requires
  Rust 1.91.0 and timed out while downloading
  `https://static.rust-lang.org/dist/channel-rust-1.91.0.toml.sha256`.
  Rust 1.99.0 was not substituted.

## Security invariants

- Direct Project authorization still runs before the R57 backing-Team lookup.
- No caller-supplied Team ID, membership, Project grant, or Main Merge authority
  is created by the R57 correction.
- Direct Project grants retain precedence over governance access.
- Governance grants provide approved content access and do not grant Project
  administration or Main Merge without a direct Project edit grant.
- P0011B and P014A fail-closed identity and opt-in guards remain unchanged.
- Team-derived runtime remains disabled.

## Remaining blockers and next steps

1. Preserve the full shared Backend result in Hosted CI after publication;
   the local CI-equivalent run is green on the disposable `penpot_ci_qa1` topology.
2. Obtain a fresh `git fetch origin development`; the cached remote ref is not
   sufficient for publication.
3. Provide the pinned Rust 1.91.0 toolchain or network access to complete WASM.
4. Decide whether the five unrelated ClojureScript formatting findings are
   accepted as pre-existing or require a separate owner and change.
5. Keep licensed Nitrate available for Admin Console-enabled production paths.
6. Human publication preflight and Hosted CI remain required after all local
   blockers are resolved.

No Push, PR, deployment, workflow change, migration or production activation was
performed. Issue #150 remains PARTIAL / NO-GO.
