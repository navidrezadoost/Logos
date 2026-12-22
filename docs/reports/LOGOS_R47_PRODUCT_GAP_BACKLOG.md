# LOGOS R47 — Product Gap Backlog

This backlog records only gaps observed or confirmed during the R47 integration
assessment. It does not authorize new product policy.

| ID | Feature | Reproduction | Expected | Actual | Severity | Evidence | Corrective scope | Acceptance | Dependency |
|---|---|---|---|---|---|---|---|---|---|
| R47-UI-001 | Frontend runtime | Start the checkout without generated frontend assets or `node_modules`. | Frontend dev server starts and serves the approved dashboard and Project routes. | No generated `frontend/resources/public/index.html` or installed package tree; browser journey could not start. | P0 integration blocker | Checkout inspection and startup discovery. | Prepare an isolated frontend build environment; do not alter product policy. | Frontend starts on an isolated URL; sign-in and dashboard routes load. | Environment preparation; no code change yet. |
| R47-AUTH-002 | Registration | Call `register-profile` after a successful `prepare-register-profile`. | Approved registration completes when configured dependencies are available. | Backend returns `nitrate-unavailable` because live Nitrate is unavailable. | P0 release dependency | HTTP response from isolated backend. | Obtain approved Nitrate licensing and service configuration. | Registration succeeds with live approved Nitrate and keeps fail-closed behavior on outage. | CTO/licensing decision. |
| R47-ORG-003 | Organization team setup | Call `create-team` for the authenticated Organization owner. | Team creation follows the approved Organization policy. | Request reaches the Nitrate dependency and returns `nitrate-unavailable`. | P1 integration blocker | HTTP response from isolated backend. | Define the approved Nitrate-backed team path or an authorized local test substitute. | Owner/admin team journey passes with Nitrate available; unauthorized roles remain denied. | CTO/licensing decision. |
| R47-UI-004 | Organization dashboard | Sign in through the browser and open Organization dashboard. | Organization, role and Project navigation render with loading, empty and error states. | Not tested because the frontend could not start. | P1 unverified | Missing frontend build artifacts. | Build isolated frontend runtime and test real routes. | Browser evidence for owner, admin, member and unauthorized states. | Environment preparation. |
| R47-BR-005 | Branch workflow UI | Open a Project, create/select a Branch, request Review and inspect Merge state. | UI reflects server policy, stale Review state and Main Merge blockers. | Not tested in browser. | P1 unverified | R46 backend evidence exists; no R47 browser run. | Run browser workflow after frontend environment preparation. | Branch creation, Review, stale approval and Merge denial/allowance match backend. | Frontend runtime. |
| R47-AUTH-006 | UI/server authorization parity | Attempt Project edits and Main Merge as direct Viewer, governance-only Owner/Admin and revoked user. | UI may hide unavailable actions, and server must deny every unauthorized RPC. | Browser parity not tested; backend R46 negative tests pass. | P0 unverified integration | R46 Backend suites; no browser session. | Execute the matrix through the real UI and capture RPC responses. | No UI-only protection; all negative RPCs fail closed. | Frontend runtime. |
| R47-ACT-007 | Activity integration | Perform Organization Project and Branch actions, then open the Activity surface. | One permission-safe board shows actor, action, target and time. | No unified Activity Board route or durable product activity surface was found in the approved architecture audit. | P1 product gap | Architecture matrix and source inventory. | Separate product design and durable activity-store scope. | CTO-approved contract plus route and retention tests. | Issue #160 / product decision. |
| R47-SNAP-008 | Immutable snapshots | Create and browse a manual SemVer snapshot from the UI. | Snapshot is immutable, uniquely labeled and branchable. | No snapshot registry or UI was found. | P1 product gap | Architecture matrix. | Design snapshot identity and retention before implementation. | Snapshot, archive and branch-from-snapshot acceptance tests. | Issue #158 / product decision. |
| R47-ROLE-009 | Product design roles | Assign UX/UI Designer or UX Researcher and select a reviewer. | Approved fixed role capabilities drive review eligibility. | No product-role registry was found; current permissions use native owner/admin/editor/viewer roles. | P1 contract gap | Architecture matrix and review source. | Approve capability map and migration/backfill rules. | Reviewer eligibility and denied Merge/Main paths are tested. | Issue #154 / CTO decision. |
| R47-TEAM-010 | Team-derived runtime | Enable Team-derived Project access in a local runtime. | Runtime remains disabled until licensing and precedence are approved. | Feature is intentionally disabled. | P0 governance blocker | R46 negative test and product directives. | No implementation under R47. | Explicit CTO approval, Nitrate clearance and full precedence matrix. | Issue #150 / licensing. |

## Priorities

1. Prepare a separate frontend build/runtime environment and repeat the browser
   journeys.
2. Resolve the Nitrate licensing and service dependency before claiming complete
   Organization onboarding or Team management.
3. Keep Team-derived runtime disabled and preserve direct-grant precedence.
4. Define Activity Board and immutable snapshot contracts before UI work.
5. Add browser/server authorization parity evidence after the frontend is live.

## R48 update — 2026-12-22

The frontend preparation gap was narrowed but not closed. `pnpm install
--frozen-lockfile` completed with the committed lockfile, while the official
`pnpm run build:app` stopped because `/opt/emsdk/emsdk_env.sh` is missing. No
application bundle was generated, and no browser journey could be run. Chrome
Control could not open the local URL and the connected Chrome extension was
unavailable.

| R48 evidence | Status | Consequence |
|---|---|---|
| R47-UI-001 Frontend runtime | BLOCKED | Emscripten SDK and a serveable bundle are still required. |
| R47-UI-004 Organization dashboard | NOT TESTED | Browser route evidence remains unavailable. |
| R47-BR-005 Branch workflow UI | NOT TESTED | Review and Merge UI evidence remains unavailable. |
| R47-AUTH-006 UI/server parity | NOT TESTED | Backend authorization evidence is not browser evidence. |

The R47 API evidence for isolated Backend readiness, sign-in, Organization and
Project listing remains valid. Registration and Team setup still depend on the
unresolved Nitrate service. Team-derived runtime remains disabled.

## R49 update — 2026-12-22

The Frontend toolchain blocker is resolved locally with the repository-pinned
Emscripten 4.0.6 image. The official WASM, ClojureScript and asset builds now
produce a usable application bundle. A real local Chrome process loaded the
bundle through temporary Nginx on `127.0.0.1:3449` and reached the Backend.

The authenticated UI then called `get-profile` and received HTTP 503
`nitrate-unavailable`. The Dashboard acceptance test consequently timed out
waiting for `dashboard-header`. This is a licensing/service blocker and was
not bypassed. Organization, Project, Branch, Review and Main Merge browser
journeys remain untested. `pnpm run test:scss-tokens` also has one existing
merge-dialog token assertion failure.

| R49 evidence | Status | Consequence |
|---|---|---|
| R47-UI-001 Frontend runtime | PARTIAL | Build and serve now work; authenticated runtime still needs Nitrate. |
| R47-UI-004 Organization dashboard | BLOCKED | `get-profile` returns `nitrate-unavailable`. |
| R47-BR-005 Branch workflow UI | NOT TESTED | No authenticated Project route was reached. |
| R47-AUTH-006 UI/server parity | NOT TESTED | Browser authorization matrix remains pending. |

Priority order is now: provide approved Nitrate access, rerun authenticated
browser journeys, then resolve the SCSS token assertion before a Frontend PASS.
Team-derived runtime remains disabled.

## R50 update — 2026-12-22

R50 repaired the SCSS token use in `workspace/branches.scss` and verified the
pinned Frontend build path. The generated bundle loads in real local Chrome and
reaches the isolated Backend. Authenticated `get-profile` still returns HTTP
503 `nitrate-unavailable` because the approved Nitrate/Admin Console service
and license are absent. This remains a dependency blocker; no fallback or
bypass was added.

| R50 evidence | Status | Consequence |
|---|---|---|
| R47-UI-001 Frontend runtime | IMPROVED | Pinned WASM, ClojureScript and asset builds pass locally. |
| R47-UI-004 Organization dashboard | BLOCKED | Authenticated startup stops at `get-profile` HTTP 503. |
| R47-BR-005 Branch workflow UI | NOT TESTED | Project and Branch routes require the approved Nitrate dependency. |
| R47-AUTH-006 UI/server parity | NOT TESTED | Browser authorization matrix remains pending. |

SCSS token coverage now passes. The next authorized step is to provide the
licensed Nitrate service and repeat the authenticated browser matrix. Team-
derived runtime remains disabled.

## R51 update — 2026-12-22

R51 found a configuration mismatch. The R47 isolated HTTP suite explicitly
uses `disable-admin-console`, while the R49/R50 browser Backend inherited the
default Admin Console flag. The extra `disable-nitrate` token did not remove
`:admin-console` from the effective Backend flags, so `get-profile` still
called Nitrate and returned 503.

The documented local development mode with `disable-admin-console` is
supported for independent Organization and Project journeys. A disposable
re-run with that mode passed sign-in, `get-profile`, session refresh, team and
Project listing, Project opening and file discovery in real Chrome. Production
Admin Console-enabled deployments still require licensed Nitrate and retain
fail-closed behavior.

| R51 evidence | Status | Consequence |
|---|---|---|
| R47-UI-001 Frontend runtime | IMPROVED | Frontend and disabled-Admin-Console Backend run together locally. |
| R47-UI-004 Organization dashboard | PARTIAL | Owner dashboard works with a team-scoped route; full role matrix remains. |
| R47-BR-005 Branch workflow UI | NOT TESTED | Branch Review and Merge browser actions remain outstanding. |
| R47-AUTH-006 UI/server parity | PARTIAL | Owner path is exercised; negative browser identities remain pending. |
| R47-AUTH-002 / R47-ORG-003 Nitrate paths | BLOCKED | Registration and licensed Team management still need Nitrate. |


## R52 update — 2026-12-22

R52 corrected the R51 SHA record: R51 started at `110c85b17aed0dcb77bf710c0708e09dec01e2e2` and ended at `4b93bef9b2cebe0bd3163c20e087d55361adfe67`. The current R52 browser run reused the documented disposable development mode with `disable-admin-console`, PostgreSQL 18.7 database `logos_r47`, Valkey logical DB 2 and the pinned frontend bundle. The prior R51 owner browser evidence remains valid for sign-in, profile, dashboard, Project listing, Project opening and file discovery. R52 could not extend the browser matrix because the existing fixture password was rejected by the fresh backend session; no password or database mutation was made.

The Branch Review and Main Merge focused backend suites passed with 77 tests and 578 assertions. The P014A namespace was not run to completion on the R47 database: its fail-closed identity guard rejected the non-designated database before runtime startup. This is a safety result, not a P014A functional pass.

| R52 evidence | Status | Consequence |
|---|---|---|
| R47-UI-004 Organization dashboard | PARTIAL | Prior owner browser path passes; new role matrix is not complete. |
| R47-BR-005 Branch workflow UI | NOT TESTED | No authenticated browser Branch/Review action was executed in R52. |
| R47-AUTH-006 UI/server parity | PARTIAL | Backend authorization evidence passes; browser negative identities remain pending. |
| R47-AUTH-002 / R47-ORG-003 Nitrate paths | BLOCKED | Licensed Nitrate remains required for Admin Console-enabled production paths. |

## R53 update — 2026-12-22

R53 recovered the dedicated P014A environment without changing its guard. A
fresh PostgreSQL 18 / Valkey 9 network using `penpot_p014a_ci`, role
`penpot_p014a`, Valkey DB 15 and HTTP port 34530 passed **48 tests and 658
assertions** with zero failures. R52's guard failure was caused by using the
R47 interactive database as the P014A target; that database remains unsuitable
for P014A.

R53 also exercised real Chrome sessions in the disabled-Admin-Console
 development mode. The direct Project owner could sign in, open the Project,
list files and create a Branch. A new cross-Organization outsider with no
membership or Project grant received HTTP 404 for `get-project-files` and
`create-logos-branch`, with no branch side effect. The full role matrix and
browser Review/Main Merge flow remain incomplete because the available fixture
lacked same-Project roles and the onboarding overlay blocked the Branch UI.

| R53 evidence | Status | Consequence |
|---|---|---|
| P014A isolated HTTP | PASS | Dedicated identity and guard verified; 48/658 green. |
| R47-UI-004 Organization dashboard | PARTIAL | Owner and outsider browser evidence exists; full role matrix remains. |
| R47-BR-005 Branch workflow UI | PARTIAL | Owner Branch RPC passes; UI Review/Merge actions await a complete fixture. |
| R47-AUTH-006 UI/server parity | PARTIAL | Owner allow and outsider deny are browser verified; remaining roles await R54. |
| R47-AUTH-002 / R47-ORG-003 Nitrate paths | BLOCKED | Licensed Nitrate is still required for production Admin Console paths. |

## R54 update — 2026-12-22

R54 created a separate disposable browser environment (`r54-net`, PostgreSQL
18 database `r54_browser`, Valkey DB 4, Backend port 16062) and seeded the
approved identity scenarios. Real Chrome sessions verified Direct Editor write
access, Direct Viewer read-only behavior, governance reads without Project
administration, revoked and cross-Organization denial, and no side effects for
denied mutations. The owner successfully created a Branch through the browser
RPC path.

The pinned frontend still displayed the onboarding overlay during the Branch
UI attempt, so Review, stale Review and Main Merge browser controls remain
unverified. The overlay was not bypassed. R54 therefore remains partial.

| R54 evidence | Status | Consequence |
|---|---|---|
| R47-UI-004 Organization dashboard | PARTIAL | Deterministic Owner/Admin/Member/Viewer sessions exist; governance-owner split needs a second Organization fixture. |
| R47-BR-005 Branch workflow UI | BLOCKED | Onboarding overlay intercepts the Project card; R55 must repair supported fixture state. |
| R47-AUTH-006 UI/server parity | PARTIAL | Server allow/deny behavior is verified across the seeded matrix; browser controls remain incomplete. |
| R47-AUTH-002 / R47-ORG-003 Nitrate paths | BLOCKED | Licensed Nitrate remains required for production Admin Console paths. |

## R55 update — 2026-12-22

R55 completed the onboarding flow through real Chrome interactions in a new
PostgreSQL 18 / Valkey DB 4 disposable environment. The supported question flow
and **Continue without team** action set `:onboarding-viewed` and removed the
overlay. The prior Branch UI blocker was also traced to an empty frontend
`config.js`; R55 injected flags only in the disposable proxy, without changing
repository frontend assets.

The browser then created a Branch, created a Review request, assigned a direct
Project admin reviewer, approved it in a separate session, and executed
**Merge to Main** as the direct Project owner. The merge had no content delta,
so the evidence covers authorization and state transitions.

A contract mismatch remains: governance Owner/Admin currently receive content
read/edit flags but no Project grant administration and no Main Merge without a
direct Project edit grant. This differs from the requested unrestricted
Owner/Admin product decision and needs CTO resolution. Hosted CI and fresh
remote verification are still pending.

| R55 evidence | Status | Consequence |
|---|---|---|
| Onboarding completion | PASS | Supported UI flow closes both onboarding modals. |
| Branch UI creation | PASS | Real Chrome created `r55-ui-branch`. |
| Review request and approval | PASS | Separate reviewer session approved the request. |
| Main Merge UI | PASS | Direct owner executed approved merge; no content delta. |
| Governance Owner/Admin contract | OPEN | Content access and Project administration remain different. |
| Hosted CI / publication | PENDING | No fresh remote evidence; no push performed. |

## R56 update — 2026-12-22

R56 completed the missing real-content browser proof in a new disposable
PostgreSQL 18 / Valkey DB 4 environment. The owner drew a Rectangle on a Branch;
a separate direct Project Admin reviewer approved it; and the owner merged it to
Main. Main advanced to `revn=1`, and a fresh `get-file` plus a new workspace
load showed the Rectangle. This closes the R55 no-content limitation for the
content path.

R56 also ran independent governance scenarios. Governance-only Owner/Admin
profiles could list Project files, while direct Viewer grants overrode their
edit capability. Grant administration stayed denied without a direct Project
owner/admin grant. Direct Viewer, outsider, member and revoked identities all
received 404 for approved Main Merge execution.

A reproducible contract gap remains in `create-file`: governance-only Admin
permission resolution allows content edit, but the command then requires a Team
row and returns `team-does-not-exist`. This needs a CTO contract decision before
any implementation. Fresh remote verification remains blocked by a GitHub
connection reset, and hosted CI is pending for the unpublished R56 baseline.

| R56 evidence | Status | Consequence |
|---|---|---|
| Real content Branch and Main Merge | PASS | Durable content delta and Main revision change are proven. |
| Governance read and Direct Viewer precedence | PASS | Direct grants retain precedence over governance access. |
| Negative Main Merge matrix | PASS | Unauthorized identities fail closed with 404. |
| Governance-only `create-file` | OPEN | Team lookup conflicts with governance content-edit resolution. |
| Fresh remote and Hosted CI | BLOCKED/PENDING | No publication or hosted qualification is claimed. |

## R57 update — 2026-12-22

R57 proved the R56 `create-file` discrepancy. The Project had a valid native
backing Team, but Governance-only Admin was not a member of that Team, so the
membership-aware `teams/get-team` lookup returned `team-does-not-exist` after
Project content authorization had already succeeded.

The narrow correction reads the existing `project.team_id` backing Team after
`check-edition-permissions!`. It adds no Team membership, Team role,
Project-grant administration or Main Merge authority. A new Governance Admin
HTTP regression passes, and the Organization HTTP suite now reports 48 tests
and 659 assertions with zero failures. Permission precedence, Branch Review
HTTP and native standalone compatibility also pass.

Fresh browser verification against the new source and fresh remote access are
still required before publication.

| R57 evidence | Status | Consequence |
|---|---|---|
| Governance-only file creation | PASS | Existing native File persistence now works after Project authorization. |
| Direct Viewer and unauthorized denial | PASS | Existing fail-closed authorization remains green. |
| Native standalone compatibility | PASS | 17 tests and 120 assertions pass. |
| Fresh browser verification | NOT TESTED | Source-backed browser runtime remains required. |
| Fresh remote and Hosted CI | BLOCKED/PENDING | No publication or hosted qualification is claimed. |

## R58 update — 2026-12-22

R58 reviewed the R57 backing-Team lookup and confirmed the security boundary:
Project authorization runs first, the lookup follows only the authoritative
`project.team_id`, and deleted backing rows are rejected. Focused disposable
suites pass: Organization HTTP 48/659, permission precedence 10/51, Branch
Review 5/80, P0011B 4/81 and native standalone 17/120.

The fresh source-backed browser environment was created, but identity seeding
failed closed with `nitrate-unavailable`; no R58 browser role or content-merge
result is claimed. The full shared suite remains blocked by an external
connection refusal. Frontend JS/SCSS checks and token/CSS tests pass, while the
official WASM build is blocked by the unavailable Rust 1.91.0 download and
ClojureScript formatting reports five unrelated pre-existing files.

| R58 evidence | Status | Consequence |
|---|---|---|
| R57 source security review | PASS | No Team substitution, membership or grant authority was added. |
| Focused backend regression suites | PASS | All listed disposable suites passed with zero failures. |
| Fresh browser role and persistence matrix | BLOCKED | Nitrate identity seeding failed closed. |
| Full shared Backend suite | BLOCKED | External connection refusal remains unresolved. |
| Frontend quality and WASM build | PARTIAL/BLOCKED | JS/SCSS checks pass; formatting and Rust toolchain remain open. |
| Fresh remote and publication preflight | BLOCKED/NO-GO | GitHub fetch reset the connection; no push was attempted. |

## R59 update — 2026-12-22

R59 reproduced the browser runtime with a new PostgreSQL 18 and Valkey 9
disposable environment. The previous `nitrate-unavailable` result was traced
to the Backend flags: `disable-nitrate` does not disable the profile enrichment
call, while `disable-admin-console` is the documented local mode that prevents
that Nitrate dependency. With `disable-admin-console` and
`disable-email-verification`, all seeded identities registered and authenticated.

Real Chrome then verified the current R57 source: Owner and Admin file creation,
Direct Viewer read-only precedence, revoked and cross-Organization denial, Branch
creation, Review assignment and approval, and Main Merge with a real Rectangle
content change. Main advanced to revision 1. These results are local evidence
only and do not qualify unpublished commits for Hosted CI.

| R59 evidence | Status | Consequence |
|---|---|---|
| Browser identity seeding | PASS | Local disabled-Admin-Console mode works without Nitrate. |
| Browser authorization matrix | PASS | Allow/deny and Direct Viewer precedence are source-backed. |
| Real-content Branch and Main Merge | PASS | Rectangle persisted and Main revision advanced. |
| Full shared Backend suite | PENDING | R59 is still collecting the CI-equivalent run result. |
| WASM build | BLOCKED | Image has Rust 1.99 only; pinned Rust 1.91.0 download timed out. |
| Frontend ClojureScript format | BLOCKED | Five unrelated pre-existing files remain unformatted. |
| Fresh remote and publication | BLOCKED | GitHub fetch reset the connection; no Push was attempted. |


## R60 update — 2026-12-22

The R59 evidence was reconciled and the exact pinned local render image was
reused. `logos-render-wasm-build:4.0.6` contains Rust 1.91.0 and Emscripten
4.0.6. A fresh frontend WASM build completed with exit 0 and regenerated
`frontend/resources/public/js/render-wasm.js` and `.wasm`. The application
release and library builds also completed in the supported Java 27 development
image with the process-local Java flag wrapper; the asset build completed on
the host.

The five ClojureScript formatter findings were deterministic `cljfmt 0.16.6`
formatting changes only. They were corrected in the R60 working tree and the
formatter check now passes. No semantic source change was made.

The R46/R59 shared Backend assertion difference remains an evidence-quality
item. `backend/tests.edn` is unchanged, the Organization Project namespace has
one net additional `t/is`, and the focused count is 659 in R59. The old full-run
output is not retained, so the two-assertion full-suite delta cannot be assigned
with certainty to a specific conditional namespace or runner configuration.

R60 still cannot verify a fresh remote SHA because `git fetch origin development`
returns `Recv failure: Connection reset by peer`. Hosted CI for the unpublished
chain remains pending. Team-derived runtime stays disabled, Nitrate licensing
remains unresolved, and Issue #150 remains PARTIAL / NO-GO.
