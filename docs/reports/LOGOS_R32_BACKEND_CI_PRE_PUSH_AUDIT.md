# LOGOS R32 — Backend CI Pre-Push Audit

**Issue:** #150
**Branch:** `development`
**Audited local HEAD:** `1e582372857cbb02452ec6223109dd0dba71ec25`
**Fresh remote HEAD:** `461899d2f9d04ce4746e306616fa7d59ae5f50f6`
**Recommendation:** COMPLETE / NOT READY

## Git and commit chain

The checkout is on `development` at the expected R31C SHA. The working tree was
clean before this report. `git fetch origin development` succeeded through the
approved proxy. `origin/development` is an ancestor of local HEAD, so the local
chain is a fast-forward continuation with no merge commit or rebase.

Outgoing commits, in order, are:

| Commit | Scope |
|---|---|
| `8354feb` | R25 shared Backend failure triage report |
| `5a55578` | R26 PgArray decoding fix, focused test, report |
| `55a3f20` | R27 Logos Branch Malli schema reference fix and report |
| `dc9fe09` | R28B CF6 probe replacement and report |
| `502dfa6` | R29 P0011B isolation design report |
| `8dffc31` | R30C P0011B disposable job, test, rehearsal rename, report |
| `e55e062` | R31 soft-delete contract review report |
| `1e58237` | R31C fail-closed Project test correction and report |

All eight commit messages pass `./scripts/check-commit`. The complete outgoing
diff contains 16 files: the Backend workflow, two intended production fixes,
three focused test changes, the P0011B test and rehearsal rename, and the R25–R31C
reports. No unrelated module, migration, release, or deployment file appears.

`git diff --check origin/development...HEAD` has one failure: a new blank line at
EOF in `docs/reports/LOGOS_R25_SHARED_BACKEND_FAILURE_TRIAGE.md`. This is a
documentation-only whitespace defect, but it means the outgoing diff does not
currently pass the required diff check. It must be cleaned before publication.
No source or test behavior was changed to work around this audit finding.

## Security and scope audit

The outgoing production diff is limited to:

- `backend/src/app/rpc/commands/management.clj`: decode the Team row before
  feature resolution in the R26 clone-template path.
- `backend/src/app/rpc/commands/logos_branches.clj`: use the registered Malli
  permissions schema value in Logos Branch metadata.

R15 Main Merge authorization and its Team-derived denial path are outside the
outgoing diff and remain unchanged. R16 disposable reset guards remain fail
closed. No permission predicate, feature flag default, migration, or production
activation was relaxed. Team-derived runtime access remains disabled.

R28B replaces the obsolete CF6 probe with the approved serialization test; it
does not weaken a production lock or authorization rule. R31C changes only the
historical Project test assertion and adds its validation report; production
Project authorization remains fail closed for deleted Projects.

The historical P0011B rehearsal still contains its explicit restore endpoint and
personal data-directory assertions, but its namespace is
`backend-rehearsals.*`, which does not match the `.*-test$` Kaocha discovery
pattern. The normal Backend job explicitly skips the new disposable P0011B
namespace, and the dedicated job runs it with explicit opt-in and target checks.

## Three-job workflow mapping

The committed `.github/workflows/tests-backend.yml` defines three independent
required jobs:

| Job name | Service identity | Test selection |
|---|---|---|
| `Backend Tests` | PostgreSQL 17 `penpot_ci_qa1`, Valkey DB 1 | Full suite, skipping P014A HTTP and P0011B disposable namespaces |
| `Backend P0011B Disposable Authorization` | PostgreSQL 18 `penpot_p0011b_qa1`, Valkey DB 14 | Focused P0011B disposable suite with explicit opt-in |
| `Backend P014A Isolated HTTP` | PostgreSQL 18 `penpot_p014a_ci`, Valkey DB 15 | Focused Organization Project HTTP suite with explicit opt-in |

The isolated jobs use separate service containers, database names, roles, and
Valkey logical databases. Their validators check disposable authorization,
exact URI identity, PostgreSQL version, and migration safety before destructive
fixtures. The shared job excludes both isolated namespaces, so they are not
double-executed there. No required test step has `continue-on-error`; the only
such setting is on diagnostic artifact upload. Test commands return their native
nonzero status.

All three jobs use the pinned `penpotapp/devenv` digest
`sha256:ec25527d8873e45044dc059d28ad170135ac02d398c9be082bb1c1289b08d72f`.
The workflow triggers on pull requests touching Backend/common/workflow paths
and on pushes to `develop`, `staging`, and `development` for those paths.
Workflow YAML parsed successfully with three job keys. No workflow change is
proposed under R32.

Required hosted check names are therefore:

- `Backend Tests`
- `Backend P0011B Disposable Authorization`
- `Backend P014A Isolated HTTP`

## Focused validation inventory

| Failure group | Fix commit | Local evidence | Security-negative evidence | Hosted requirement |
|---|---|---|---|---|
| R26 Management PgArray | `5a55578` | Focused clone-template validation recorded in R26 report | Team feature decoding preserves authorization path | Run in shared Backend job |
| R27 Malli documentation | `55a3f20` | Documentation RPC suite passed after direct schema reference fix | Existing permission schema behavior retained | Run in shared Backend job |
| R28B CF6 serialization | `dc9fe09` | Replacement probe validation recorded in R28 report | Lock-order safety assertions retained | Run in shared Backend job |
| R30C P0011B disposable authorization | `8dffc31` | 3 tests, 76 assertions, 0 failures in disposable PostgreSQL 18/Valkey 9 run | Wrong target, missing opt-in, and destructive reset guards fail closed | Run in dedicated P0011B job |
| R31C Project soft-delete contract | `1e58237` | Project: 10/57; permissions: 10/47; Trash/recovery: 1/15, 1/16, 1/22; HTTP: 46/598, all zero failures | Deleted reads, stale grants, Team-only access, Trash boundaries validated | Run shared and dedicated jobs |

These are focused results. There is no complete local execution result for the
full shared Backend suite, so this audit does not claim that the full suite is
green.

## Remaining risks and prerequisites

| Finding | Classification |
|---|---|
| Outgoing `git diff --check` fails on the extra EOF blank line in the R25 report | Publication blocker |
| Full shared Backend suite has not run on the final local chain | Hosted validation requirement |
| Pinned `penpotapp/devenv` digest was not pulled independently in this audit | Hosted validation requirement |
| GitHub branch protection/rulesets and required-check enforcement were not inspected | Human governance prerequisite |
| PostgreSQL 17 shared and PostgreSQL 18 isolated behavior must be confirmed by hosted jobs | Hosted validation requirement |
| Nitrate licensing and the proposed role hierarchy remain unresolved product blockers | Non-CI product blocker |

The service names, ports, opt-ins, and logical database identities match the
committed workflow. No accidental loopback or persistent developer database
endpoint is used by the new automated jobs.

## Recommendation

**COMPLETE / NOT READY.** The commit chain and security topology are suitable for
controlled publication, but publication should wait until the R25 report's
trailing blank line is removed and the outgoing `git diff --check` passes. After
that documentation-only cleanup, the human operator can publish and require all
three named Backend checks. Hosted success must be verified from the exact
published SHA; focused local results do not replace that evidence.

No agent push, deployment, production activation, permission change, workflow
change, or Issue #151 activity occurred. Issue #150 remains **PARTIAL / NO-GO**.
