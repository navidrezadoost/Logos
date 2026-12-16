# LOGOS — Dual-Agent Development & Continuous Integration Workflow

**Document ID:** LOGOS-DEV-WORKFLOW-001
**Version:** 1.1.0
**Date:** 2026-12-16
**Audience:** Deepseek, GapGPT / Codex, CTO, Product Owner
**Language:** English — engineering instructions and evidence records
**Status:** Proposed LOGOS-GOV-001 repository policy amendment. Effective only after PO approval and integration into `development`; it does not authorize new implementation scope or waive unresolved security controls.

> **Primary rule:** Work in your own clone and your own persistent development branch. Integrate accepted changes through `development`, not through another agent's workspace or directly through the other agent's branch. Synchronize before work, before PR submission, whenever a relevant change is integrated at a safe checkpoint, and after every accepted merge. Resolve conflicts deliberately, retest, and preserve both contributors' work.

---

## 1. Purpose and scope

Logos is developed by two engineering agents on the Product Owner's local computer, using independent Git repositories and a single central integration branch on GitHub. The purpose of this workflow is to enable continuous parallel engineering without switching branches in a shared working directory, overwriting local work, or maintaining two divergent versions of the product.

The central repository is the authoritative location for accepted development. Neither agent's local branch is authoritative until its changes have passed review and been integrated into `development`.

This document defines workspace ownership, branch responsibilities, task authorization, synchronization, conflict resolution, review, testing, merge acceptance, security boundaries, failure recovery and reporting. It applies to product implementation, bug fixes, tests, documentation and authorized infrastructure changes. It does not redefine the product's Organization, Project, Design Branch, Review, Handoff or Merge semantics. Product-level design branches are distinct from Git source-code branches.

### 1.1 Relationship to previous governance

The PO directed a simpler operational model: two independent local clones, two persistent agent branches, one central development branch, regular merge-based synchronization and PR integration. This is the model used for the current Sprint 001 assignments. The earlier VM-based workspace proposal and separate temporary task/integration branches are not mandatory steps in this normal Git workflow. The PO's task-specific authorizations for discovery and audit already superseded the old execution hold for those tasks; implementation remains subject to its own approved scope.

This document records that operational change rather than silently declaring all previous gates passed. `LOGOS_DEVELOPMENT_GOVERNANCE.md` (v2.0.0, 2026-12-15) and `LOGOS_MASTER_PROJECT_HANDOVER_2026-12-15_FA.md` retain their relevance for product constraints, security, independent review, provenance, incident handling, and release decisions. Where their old topology or publication status conflicts with the documented and PO-directed dual-clone model, use this operational topology and the verified synchronization receipt below. The amended root `AGENTS.md` and this document must be integrated together. Until LOGOS-GOV-001 is accepted, the existing root prohibition on agent-initiated pushes remains in effect; the PO may perform authorized publication from a human-operated shell. After integration, the explicit assigned-branch exception applies only within approved tasks. A genuine policy conflict outside that scope must be referred to the PO/CTO; neither agent may self-authorize an exception.

Two clones separate Git working state; they are **not an OS security sandbox**. The previously proposed stronger environment isolation, trusted staging qualification, effective GitHub protection, publication-content review and non-Docker CI qualification must not be reported as completed merely because the clones work. No blanket execution or production GO is implied. Routine operations within an approved task do not require repeated authorization.

## 2. What has already been done

### 2.1 Baseline reconstruction and publication

The original local repository contains historical branches and a working checkout with uncommitted changes. It is not a clean, current development checkout for the agents. The PO established a separate, parentless sanitized snapshot of the previously accepted product source, checked its identity and exported it to an independent bundle. The previously accepted historical source and clean snapshot differ in four tracked paths associated with the documented security cleanup:

| Path | Disposition in clean snapshot |
| --- | --- |
| `backend/scripts/_env` | Modified; hardcoded management API key removed from default configuration |
| `docker/devenv/Dockerfile` | Modified; static TLS key/certificate copy behavior corrected |
| `docker/devenv/files/Caddyfile` | Modified; internal TLS configuration |
| `docker/devenv/files/selfsigned.key` | Removed |

These are recorded source differences, not proof that all runtime behaviors or security controls are correct. Outstanding working-tree changes in the original repository were deliberately left intact; their authorship, acceptance and applicability must be verified before selective recovery in a separately authorized task. Never copy that entire dirty directory into a development clone.

| Identifier | Value |
| --- | --- |
| Historical accepted source commit | `e2d80356a9d88726a019ebbbafb99dc80698c91f` |
| Historical accepted source tree | `ffe1bffb774e9fff1ffdc20cb2ac2bded8f454da` |
| Initial clean-root commit | `7028fe1905ce6a7287aa9c4c0f27a226bc1af626` |
| Initial clean-root tree | `7a12421fb429e378ecf8b2bd0ea6f86fb79997cc` |
| Root parent count / reachable commit count | 0 / 1 |
| Legacy GitHub main at synchronization | `0d643e3bf0eadcc8e921d000f702e488bff70ae8` |

Initially, all three new development branches pointed to the old `main`. The PO then executed the one-time authorized synchronization, using exact expected old-ref leases to replace those three branch tips with the clean root and updating the two newly cloned working directories. The terminal returned `LOGOS_SYNC_COMPLETE`. The CTO independently verified all three remote SHA/tree identities, that the new root had no parents, and that `main` remained at the legacy SHA. Both agents later verified their own workspace and the common development baseline during SD-001 and QA-001.

**The bootstrap is complete for the dual-clone topology.** Do not rerun the original force-update/bootstrap script. The former local `bootstrap/public-final` ref is provenance, not a required remote branch for ordinary tasks. Its absence on GitHub is not a synchronization failure. The original clean-root SHA is the historical starting point, not a permanent task base: future tasks use the latest accepted `origin/development`.

### 2.2 Recorded engineering checkpoint (not live status)

The following checkpoint reflects the remote inspection and agent reports after PR #114 was merged on 2026-12-16. It is not live status; always query the remote before work.

| Item | Last recorded status |
| --- | --- |
| SD-001 — Source architecture discovery | Accepted as discovery, not full runtime validation |
| QA-001 — Baseline/CI audit | Accepted as audit, not CI or release qualification |
| `development` | `0a77a3c6e748fae6be03861be838f9775085d890` |
| `deepseek_develop` | `35d88ccae4529cc4c3f2967da28eb621236a2d16` — same tree, central ancestor |
| `gap_gpt_develop` | Remote `7028fe1905ce6a7287aa9c4c0f27a226bc1af626`; local fast-forward to `0a77a3c6` reported; remote sync pending |
| PR #114 — P0-052-R1/R2 | Merged by squash; independent technical acceptance not yet documented |
| LOGOS-GOV-001 | Proposed repository policy amendment; not effective before PO integration |
| LOGOS-STAB-001 | Authorized; GapGPT reports no reproduction or implementation yet |
| P0-050 — Artifact Integrity Guard | Depends on accepted P0-052 |
| Beta / Production | NO-GO; full acceptance not established |

The P0-052 author reported 57 passing contract tests and 10 passing neighboring script tests after remediation and post-merge synchronization. PR #114 was squash-merged before independent acceptance was documented. The resulting central tree and Deepseek remote tree are identical (`ae7d9f83089c12a91b9d5eecb1a197f9c05203e8`), but their commit identities differ. Do not equate merge, passing author tests, or identical trees with independent acceptance. QA-001 reported 95 passing Mousetrap tests only, not a full frontend/product pass. It also reported zero findings on the exact clean root and seven occurrences in historical refs, with scanner provenance limitations. At the last remote inspection, `development` was not protected and rulesets were empty. Existing workflows are not proof of qualified non-Docker CI. Do not copy these status values into a new task report as if freshly verified.

## 3. Repository topology and ownership

**Canonical GitHub remote:** `https://github.com/navidrezadoost/Logos.git`
**Central accepted branch:** `development`
**Local root directory:** `$HOME/Documents/Github/`

```text
GitHub: navidrezadoost/Logos
|
|-- main                  Legacy default branch; preservation only
|-- development           Single accepted development source of truth
|   |-- deepseek_develop   Deepseek's persistent branch (via PR to development)
|   `-- gap_gpt_develop    GapGPT's persistent branch (via PR to development)
`-- other historical refs  Preserve; do not merge blindly or rewrite

Local computer:
$HOME/Documents/Github/
|-- Logos/                 PO-owned original/historical repository; DO NOT USE
|-- deepseek-logos/         Independent clone; deepseek_develop
|   `-- .git/               Own HEAD, index, object database and working tree
`-- gapgpt-logos/           Independent clone; gap_gpt_develop
    `-- .git/               Own HEAD, index, object database and working tree
```

The indentation of GitHub branch names illustrates their integration relationship, not nested Git ref names. Folder names and branch names are different identifiers. The agents can edit and test simultaneously because the clones have independent Git state. They must not treat a shared host filesystem, credentials, runtime or network as automatically isolated.

| Workspace | Authorized owner | Checked-out branch | Upstream |
| --- | --- | --- | --- |
| `$HOME/Documents/Github/deepseek-logos` | Deepseek | `deepseek_develop` | `origin/deepseek_develop` |
| `$HOME/Documents/Github/gapgpt-logos` | GapGPT / Codex | `gap_gpt_develop` | `origin/gap_gpt_develop` |
| `$HOME/Documents/Github/Logos` | PO only | Historical; do not assume current | Do not use for agent operations |

### 3.1 Allowed and prohibited targets

- An agent may inspect and modify only its assigned clone and authorized task files, commit on its assigned branch, fetch the canonical remote, push only that assigned branch and open/update its authorized PR.
- `development` receives accepted changes via reviewed PRs. Neither agent directly pushes to it, changes its remote tip, or merges its own PR. The PO or an explicitly authorized non-author integrator performs integration.
- Never use `main`, `develop`, `staging`, a historical branch or a reviewer-only artifact as a substitute for `origin/development`. `development` is the exact name; it is not the upstream Penpot `develop` branch.
- Never enter the original `Logos` directory or the peer clone, even to read Git metadata, inspect a log, copy a file or run tests.
- The peer's public PR and remote commit are legitimate independent-review inputs when that review is authorized. The peer's local workspace is not.
- Normal task branches are the two persistent branches above. Do not create additional `task/*`, `integration/*`, release branches or tags as a routine step. Exceptional temporary branches require a stated need and approval; local private recovery refs may be created to preserve the agent's own work.
- No agent may change the default branch, GitHub settings, credentials, branch protection, legacy refs or publication policy without separate authority.

## 4. Roles, decision rights and communication

| Role | Responsibilities | Decision authority |
| --- | --- | --- |
| Product Owner (PO) / Chief Architect | Product scope, task authorization, architecture decisions, risk acceptance, GitHub administration, final integration approval | Final GO/NO-GO |
| CTO / Technical Coordinator | Task specs, file/domain ownership, dependencies, acceptance criteria, code review, conflict escalation, roadmap, evidence verification | Technical recommendation within approved policy; cannot invent PO approval |
| Deepseek | Scoped product implementation, regression tests, fixes, PR evidence; independent technical review of GapGPT changes when assigned | Own task scope only |
| GapGPT / Codex | Scoped implementation, QA, regression and infrastructure work; independent technical review of Deepseek changes when assigned | Own task scope only |
| Independent reviewer / security operator | Review changes not authored by that reviewer; verify security or environment controls when assigned | Evidence-backed verdict, not self-approval or automatic merge authority |

Both agents are engineers. GapGPT may implement features or fixes, not just QA; however, it cannot independently approve its own changes. Deepseek may independently review GapGPT's work. Independent review can also be performed by an authorized external reviewer or the PO. A shared GitHub login is not independent GitHub-account-level approval; distinguish technical review by a different agent from approval actually enforced by GitHub.

The PO/CTO issues task specifications in English using technical terminology. Agents return engineering results with evidence. Routine operations within an explicitly approved assignment (fetch, sync, scoped edits, tests, own-branch commit/push and authorized PR updates) do not require approval at every command. Additional authorization is required for new task scope, elevated permissions, host-wide changes, accessing a new environment, changing repository settings, risky publication, or release operations. Discovery-only approval does not authorize implementation. If approval is missing for the assigned scope, ask once, not repeatedly after approval has been provided.

Do not create unrelated issues, post administrative comments, or publish private reports automatically. PR creation and task-specific PR updates are allowed when explicitly included in the assignment. Report unexpected blockers promptly; never label a plan as implementation.

## 5. Task intake and parallel work allocation

Each task must define an ID, owner, independent reviewer, target branch, goal, scope and non-goals, relevant file/module boundaries, dependencies, acceptance tests, risks, rollback strategy and execution authorization. At task start, record the actual base commit and tree. Discover current call sites and contract behavior before editing. A historical design document is not proof of existing runtime code.

Keep one active implementation task per persistent branch. A PR must not accumulate unrelated work while it awaits review. Corrections to the same PR are part of the current task. Start a new independent task on that branch only after the previous task is merged and synchronized, or after an explicit task-switch/recovery decision. This avoids accidental inclusion of unrelated commits in a PR.

Parallelism is by independent scope, not by mechanically starting every backlog item. If both tasks need the same shared schema, RPC, API, lock ordering, manifest or migration, the CTO must coordinate ownership or define the order before simultaneous changes. A task whose prerequisite is not merged cannot proceed on an unaccepted peer candidate unless a specific dependency plan is approved.

Current examples: P0-052 is a separate release-artifact metadata contract, not the existing design-merge `:kind` field. P0-050 consumes the accepted P0-052 contract and must wait for its accepted merge. LOGOS-STAB-001 addresses restricted database runtime startup and is independent of P0-052. F7/H3 and production release remain outside current scope unless separately approved.

## 6. Mandatory workspace preflight

Initialize the agent session directly in its assigned clone. On every session start or restart, check the physical current directory using `pwd -P` only. If it is wrong, do not list files or run Git there; restart or explicitly enter the assigned clone and verify it before any repository operation. Do not use a wrong inherited working directory for implicit tool calls. Run the following in a Bash shell as the agent, before every task and again before committing or pushing when appropriate. Select exactly the pair for your own assignment. These commands do not change another workspace.

**Deepseek:**

```bash
WORKSPACE="$HOME/Documents/Github/deepseek-logos"
BRANCH=deepseek_develop
```

**GapGPT:**

```bash
WORKSPACE="$HOME/Documents/Github/gapgpt-logos"
BRANCH=gap_gpt_develop
```

**Common preflight (same shell):**

```bash
set -euo pipefail
URL=https://github.com/navidrezadoost/Logos.git
cd "$WORKSPACE"
test "$(pwd -P)" = "$WORKSPACE"
test "$(git rev-parse --show-toplevel)" = "$WORKSPACE"
test "$(git branch --show-current)" = "$BRANCH"
test "$(git remote get-url origin)" = "$URL"
test "$(git remote get-url --push origin)" = "$URL"
test "$(git rev-parse --abbrev-ref --symbolic-full-name '@{upstream}')" = "origin/$BRANCH"
git status --short --branch
printf 'HEAD: '; git rev-parse HEAD
printf 'TREE: '; git rev-parse 'HEAD^{tree}'
```

If a path, branch, remote or upstream differs, stop. Do not automatically switch branches, rewrite remotes or reset files. If Git reports a merge, rebase, cherry-pick or other operation in progress, complete or recover it deliberately before starting a new task. Check ignored runtime artifacts separately when needed; `git status --short` is not a complete filesystem inventory. Run commands with exit status checking; do not hide a failed Git command behind `| tail` or an unchecked pipeline.

The existing clones already exist. If an assigned clone is genuinely missing, the PO may recreate that clone from its own assigned branch after confirming no unpublished work needs recovery. Do not routinely reclone, delete directories or share `.git` objects to synchronize.

## 7. Standard synchronization procedure

### 7.1 Fetch the central and own remote refs

Use the canonical remote, with explicit refs to avoid depending on stale historical branch state. Do not fetch tags unnecessarily. These examples assume preflight has succeeded and the task is authorized.

```bash
PREVIOUS_CENTRAL=$(git rev-parse --verify origin/development)
git fetch --no-tags origin \
  "refs/heads/development:refs/remotes/origin/development" \
  "refs/heads/$BRANCH:refs/remotes/origin/$BRANCH"
# Stop on an unexpected central history rewrite.
git merge-base --is-ancestor "$PREVIOUS_CENTRAL" origin/development

git rev-parse origin/development 'origin/development^{tree}'
git rev-list --left-right --count "origin/$BRANCH...HEAD"
git rev-list --left-right --count origin/development...HEAD
```

A left/right count `A B` for `origin/development...HEAD` means A commits reachable only from central development, B commits reachable only from the local branch. Do not confuse `0 N` (candidate contains central, plus own work) with `0 0` (exactly synchronized). Compare the actual SHAs as well.

If a fetch is rejected or a previously recorded accepted ref unexpectedly moves backward or to an unrelated history, stop and investigate. Do not force-fetch or force-push to hide a branch rewrite. The one-time bootstrap rewrite is complete and is not part of this procedure.

### 7.2 Incorporate your own remote branch first

For an ordinary clean working tree:

```bash
test -z "$(git status --porcelain)"
git merge --ff-only "origin/$BRANCH"
```

If the remote own branch is ahead and the local branch is an ancestor, fast-forward. If the local branch already includes the remote, this command is harmless. If there is divergence, stop and inspect the local and remote commits; preserve your work and coordinate with the PO/CTO before reconciling. Do not overwrite another process's commit.

At the start of a **new** task, unexpected local-only commits or a still-open unrelated PR mean the previous task is not closed. Resolve the ownership/status first. During an active task, expected local-only task commits may be retained.

### 7.3 Merge accepted development into the assigned branch

```bash
test -z "$(git status --porcelain)"
git merge --ff --no-edit origin/development
# If a conflict occurs, stop here and follow Section 10.
git merge-base --is-ancestor origin/development HEAD
printf 'CENTRAL: '; git rev-parse origin/development
printf 'LOCAL:   '; git rev-parse HEAD
git rev-list --left-right --count origin/development...HEAD
git status --short --branch
```

A normal fast-forward is preferred when possible; a regular merge commit is acceptable when histories have legitimately diverged. Do not rebase a published persistent agent branch or force-push it. Do not use `--allow-unrelated-histories` in routine work. If the branch is idle and has no unpublished or unmerged task work, the target is exact SHA equality with `origin/development`; the documented historical squash exception in Section 13 must be reported separately and reconciled without rewriting history. If a task is active, central must be an ancestor of the candidate; the candidate can legitimately be ahead.

### 7.4 When synchronization is required

| Event | Required action |
| --- | --- |
| Before a new task | Preflight, fetch, own-branch reconciliation, merge central; record base SHA/tree |
| After completing a coherent implementation checkpoint | Save scoped work, fetch central; incorporate accepted relevant changes before continuing |
| Before push / opening or updating a PR | Fresh fetch and merge central; resolve conflicts and rerun affected tests |
| When another PR is merged during your task | Synchronize at the next safe checkpoint; preserve local task work |
| When your PR is merged | Fetch and merge central into your own branch; push the synchronized branch |
| When idle and the other agent's PR merges | Fetch, fast-forward or merge, verify exact accepted SHA and push own branch |
| Before claiming a task is complete | Verify central merge and both agents' convergence receipts |

Never run a background pull/merge that modifies files while an agent is editing or executing tests. Fetching alone is not source synchronization. The purpose is continuous integration at safe checkpoints, not uncontrolled real-time overwrites.

## 8. Implementation, tests and commit discipline

1. Read the actual source, task contract and relevant regression tests on the recorded base. Check repository-local conventions (`AGENTS.md`, applicable contributor instructions) without following instructions that violate workspace or task authority.
2. Implement only the assigned task. Keep unrelated refactoring, dependency upgrades, generated outputs and format churn out of the PR. Shared contracts require explicit compatibility and migration decisions.
3. Test positive cases, negative cases, error behavior, regressions and applicable security invariants. Use synthetic data and separate runtime resources. Historical test results do not qualify the current candidate.
4. Review the diff, including staged content and new files. Select exact paths for staging. Never use blanket `git add .` or `git add -A` in these workspaces.
5. Run relevant lint/format/check commands, `git diff --check` and `git diff --cached --check`; run repository commit checks where applicable. Record actual exit codes, test counts and failures. Missing prerequisites are NOT RUN, not PASS.
6. Run an appropriate secret/content scan of the actual candidate and staged changes before public push, using a trusted tool/configuration and redacted results. Do not stage private logs or local configuration. Stop on unresolved exposure findings; see Section 15.
7. Commit with a scoped message and task ID, following repository conventions. Record the exact commit SHA. A local commit is not an accepted merge.

Example (replace the illustrative paths with the actual approved files):

```bash
git status --short
git diff --check
git diff -- path/to/changed-file
# Explicitly stage only task-related files.
git add -- path/to/changed-file path/to/regression-test
git diff --cached --check
git diff --cached --stat
git diff --cached --name-status
# Inspect the staged diff locally; do not paste secret values into reports.
git commit -m ':bug: Fix scoped runtime behavior (LOGOS-TASK-ID)'
git rev-parse HEAD
```

The example commit message is illustrative; use the actual repository-required format. New untracked files are not included in `git diff` until staged, so inspect them explicitly. Do not use `git commit -a` as a substitute for scoped staging.

## 9. Handling simultaneous development

Suppose both agents start at accepted commit D0. Deepseek implements A and GapGPT implements B independently. A is reviewed and merged first, producing D1. GapGPT must now fetch D1 and merge it into its own branch, preserving B, resolving conflicts and retesting. B's updated candidate is reviewed and merged, producing D2. Both agents then synchronize to D2.

```mermaid
sequenceDiagram
    participant D as Deepseek / deepseek_develop
    participant C as GitHub / development
    participant G as GapGPT / gap_gpt_develop
    D->>C: Fetch D0
    G->>C: Fetch D0
    Note over D,G: Independent scoped implementation and tests
    D->>C: PR A (review + PO approval)
    C-->>D: Accepted merge D1
    C-->>G: D1 available
    G->>C: Fetch D1, merge locally, resolve and retest B
    G->>C: PR B (review + PO approval)
    C-->>G: Accepted merge D2
    C-->>D: D2 available
    Note over D,G: Both sync from central; idle branches converge to D2
```

Do not merge `origin/deepseek_develop` into GapGPT's branch or vice versa to obtain unfinished work. That would import unreviewed changes and defeat task independence. All ordinary cross-agent changes flow through accepted `development`.

If the working tree is dirty when central changes, do not immediately merge, reset or overwrite. Finish a coherent checkpoint and commit only approved task files locally, or preserve them using an explicitly scoped local recovery method; leave unrelated user files untouched. Do not push incomplete work without task permission. Once the tree is clean, synchronize and retest. If work cannot safely be checkpointed, report the reason and sync at the next safe point before submission.

## 10. Conflict resolution protocol

A conflict is not a reason to discard the other contributor's work. The agent whose branch is being synchronized owns the technical resolution, with domain review by the other engineer/CTO as needed.

### 10.1 Detect and understand

When `git merge --ff --no-edit origin/development` returns a conflict, do not continue to push or test as if the merge succeeded.

```bash
git status
git diff --name-only --diff-filter=U
git ls-files -u
git diff --cc
```

Record the central SHA, the pre-merge candidate SHA, affected paths and the overlapping changes. In a normal merge of central into an agent branch, `ours` refers to the current agent branch and `theirs` refers to the incoming central branch. Neither side automatically wins. Inspect base/ours/theirs with `git show :1:path`, `git show :2:path`, `git show :3:path` when the corresponding stages exist (add/delete cases may lack a stage). Use real paths and inspect only your own Git repository.

### 10.2 Resolve the semantics, not just conflict markers

- Preserve accepted central changes and incorporate the task's intended behavior. Review call sites, contracts, schemas, tests and error handling; resolve with knowledge of both changes.
- For migration numbering, authorization boundaries, data integrity, public interfaces, concurrency or security-sensitive code, coordinate with the relevant owner and CTO. Never silently choose the latest version or weaken a check to make tests pass.
- Do not use blanket `-X ours`, `-X theirs`, `git checkout --ours .`, `git checkout --theirs .`, or automated mass replacement. A deliberate single-file choice is permitted only with a documented reason and validation.
- A semantic conflict can exist even when Git reports no textual conflict. Check shared APIs and regressions after every merge.

### 10.3 Complete and validate

After editing each conflicted file:

```bash
# Stage each deliberately resolved path, not the whole repository.
git add -- path/to/resolved-file
git diff --name-only --diff-filter=U
test -z "$(git ls-files -u)"
git diff --cached --check
git diff --cached --stat
# When every conflict is resolved, complete the pending merge.
git commit --no-edit
git merge-base --is-ancestor origin/development HEAD
git status --short --branch
```

Run the affected unit, integration and regression tests on the resulting merged candidate. Search edited areas for unresolved conflict markers and inspect the final diff. If the merge was not a conflicted merge, `git merge --no-edit` may already have created a commit; do not run the completion command unnecessarily.

If a safe resolution cannot be determined, stop and report the exact conflict, both intended behaviors, proposed options and impact. `git merge --abort` is an available recovery operation for an in-progress merge that began from a clean tree; preserve any valuable resolution work first. Do not use `git reset --hard`, `git clean -fdx`, force-push or branch deletion to solve normal conflicts.

## 11. Pre-PR synchronization and publication

Before publishing a candidate, repeat the preflight and fetch procedure. Confirm the branch is your assigned branch. Merge latest central and rerun all affected checks, even if the earlier candidate passed. If central advanced while tests ran, refresh again before approval/merge and retest as necessary.

```bash
# After the Section 7 fetch/own-branch sync and central merge:
git merge-base --is-ancestor origin/development HEAD
test -z "$(git status --porcelain)"
git diff --check origin/development...HEAD
git diff --stat origin/development...HEAD
git diff --name-status origin/development...HEAD
git log --oneline origin/development..HEAD
printf 'CANDIDATE_SHA: '; git rev-parse HEAD
```

Inspect the full candidate diff locally, verify it contains only the approved task and accepted central changes, run the task tests and public-content checks, then push only your own branch:

```bash
git push --no-follow-tags origin "HEAD:refs/heads/$BRANCH"
```

Do not push when tests or relevant required checks fail, or when publication-sensitive findings are unresolved. If the PO explicitly authorizes a diagnostic draft PR for a blocked task, mark it clearly as not mergeable; it must still meet publication safety requirements. If push is rejected, fetch and inspect the actual remote state; never respond with force-push.

Verify the remote own-branch SHA after push:

```bash
remote_sha="$(git ls-remote --exit-code origin "refs/heads/$BRANCH" | cut -f1)"
test "$remote_sha" = "$(git rev-parse HEAD)"
```

### 11.1 Create or update one PR

Open a PR with **base `development`** and **head your assigned branch**, never `main`. With an authorized authenticated GitHub CLI:

```bash
# First check for an existing PR for this persistent branch.
gh pr list --repo navidrezadoost/Logos --state open \
  --base development --head "$BRANCH"
# If none exists for this task, create the PR using a prepared, reviewed body.
gh pr create --repo navidrezadoost/Logos \
  --base development --head "$BRANCH" \
  --title 'TASK-ID: concise engineering summary' --body-file /path/to/approved-pr-body.md
```

The body-file path is a placeholder for a file created within the agent's authorized private task area. GitHub web UI is an equivalent option. Do not expose a credential in command arguments or reports. If an existing PR is for this task, push incremental corrections to the same branch and update that PR rather than opening a duplicate. If an existing PR is unrelated, stop and coordinate task ownership.

PR body must include task ID, base SHA, changed files, behavior, test commands/results, known limitations, conflict resolution, security/publication checks and rollback impact. Never claim product-wide readiness from a narrow test. Reviewers must know which exact commit was tested.

## 12. Independent review and integration policy

### 12.1 Review the exact candidate

The reviewer examines the GitHub PR and exact head SHA, not the author's private workspace. Review includes scope, correctness, maintainability, compatibility, security, regression tests, error behavior, and whether evidence corresponds to the candidate. A reviewer may inspect a public remote commit/PR within authorized review scope; if executable testing requires a disposable checkout, use an explicitly approved location and synthetic resources without disrupting the reviewer's active branch or the author's workspace. Never merge an unaccepted candidate into your own persistent branch merely to review it.

Review dispositions: `APPROVED`, `CHANGES_REQUESTED`, or `BLOCKED` with concrete findings. The author addresses findings in new commits on the same assigned branch. Any change to the candidate head or relevant central base invalidates stale review/test claims until revalidated. An agent may not approve its own implementation, including its own CI modifications.

### 12.2 Merge gate

The PO (or specifically authorized independent integrator) merges only after verifying:

- Correct target `development`, intended head branch and task-only diff.
- Latest accepted central commit is incorporated into the reviewed candidate; no unresolved conflicts or accidental legacy history.
- Relevant tests and security checks passed on the actual candidate, and applicable CI checks are successful on the current integration state. Missing required evidence is a blocker, not a pass.
- Independent review is current, review conversations are resolved, and PO approval covers this exact candidate.
- Publication risks and known failures are handled under the applicable acceptance policy. No author self-approval or direct central push.

If GitHub branch protection or CI is not yet configured, do not represent these manual gates as technically enforced rules. The PO must explicitly decide whether the available evidence is sufficient for a limited internal development merge under the current policy. Never bypass an active required check or manufacture a passing status. Beta/production requirements are separate and not waived by a development merge.

### 12.3 Merge strategy for persistent branches

**Use GitHub's regular merge commit strategy (Create a merge commit) for routine integration.** This preserves the ancestry of the persistent agent branches. With a normal merge, the merged agent commits become ancestors of `development`, so the agent can subsequently fast-forward to the accepted central tip when it has no additional local work.

Do not use squash merge or rebase merge as the default in this persistent-branch workflow: those can create replacement commit identities and leave the original branch commits outside central ancestry, causing recurring duplicate diffs or divergence in later PRs. If a different strategy is explicitly required, the CTO/PO must define a separate safe reconciliation plan; never assume a normal pull will eliminate the divergence or force-reset a branch. Keep GitHub's automatic deletion of head branches disabled for these persistent branches (or ensure the merge does not delete them).

Use the reviewed PR in GitHub UI or an authorized integrator's merge action. Verify the actual head SHA immediately before accepting; do not delegate unqualified automatic merge authority to the author. A merge-ready PR does not grant permission to merge.

## 13. Post-merge synchronization: mandatory for both agents

Every accepted PR merge triggers synchronization of **both** agents, not only its author. The PO/CTO communicates the accepted PR number, central SHA and tree; agents fetch the actual remote rather than trusting a message alone. A stale base or stale PR diff is never used for the next task.

For an idle, clean agent with no unmerged work, run preflight and Section 7 fetch/own-branch reconciliation, then:

```bash
git merge --ff-only origin/development
test "$(git rev-parse HEAD)" = "$(git rev-parse origin/development)"
test "$(git rev-parse 'HEAD^{tree}')" = "$(git rev-parse 'origin/development^{tree}')"
test -z "$(git status --porcelain)"
git push --no-follow-tags origin "HEAD:refs/heads/$BRANCH"
# Verify remote branch matches the accepted SHA just synchronized.
remote_sha="$(git ls-remote --exit-code origin "refs/heads/$BRANCH" | cut -f1)"
test "$remote_sha" = "$(git rev-parse HEAD)"
printf 'SYNCED_SHA: '; git rev-parse HEAD
printf 'SYNCED_TREE: '; git rev-parse 'HEAD^{tree}'
```

An idle branch that cannot fast-forward is unexpected after normal merge-commit integration. Stop and diagnose the actual ancestry; do not force-reset it. The original task may not actually have been accepted, there may be unpublished work, or the PR may have used a different merge strategy.

**Historical squash exception — PR #114:** Deepseek merged central back into its persistent branch after the squash, producing `35d88cca`. The accepted central commit `0a77a3c6` is its ancestor and the two trees were verified equal. This is not exact SHA convergence. Record `SQUASH_RECONCILED / EXACT_SYNC_PENDING`; do not force-push, reset away the published commits, or import old `main`. When central advances, perform a normal merge, verify the resulting tree and ancestry, and retest. With PO approval, include the preserved ancestry in the next legitimate reviewed Deepseek PR and use a regular merge commit. Once that PR is accepted, both idle branches can fast-forward to the same central SHA. Do not manufacture an unrelated code change merely to create a PR.

For an **active** agent, do not reset to central. Finish a safe checkpoint, apply Sections 7 and 10, preserve own changes and rerun tests. Report that latest accepted central is an ancestor of the active candidate. The branch can be ahead and must not be falsely described as exactly equal. If publishing that active candidate is authorized, push it after its required checks; otherwise keep it local until ready.

If central advances again during synchronization, re-fetch and reconcile at the next safe checkpoint. The PO/CTO should record drift and request updated receipts. Do not indefinitely freeze unrelated work to wait for exact equality while another task is active. When both agents are idle after all accepted work has been integrated, all three remote branches and both local HEADs must converge to the same accepted SHA/tree.

### 13.1 Example integration receipts

```text
PR #<n> merged into development
ACCEPTED_DEVELOPMENT_SHA=<actual SHA>
ACCEPTED_TREE=<actual tree>
Deepseek: EXACT_SYNC | CONTAINS_CENTRAL_ACTIVE | SQUASH_RECONCILED / EXACT_SYNC_PENDING | BLOCKED
GapGPT:   EXACT_SYNC | CONTAINS_CENTRAL_ACTIVE | SQUASH_RECONCILED / EXACT_SYNC_PENDING | BLOCKED
```

`CONTAINS_CENTRAL_ACTIVE` is a legitimate intermediate state, not final exact convergence. Record the active candidate SHA and ahead/behind count; close its own integration cycle when its PR is merged. A task that has been accepted centrally but still awaits a peer sync receipt is `MERGED / SYNC PENDING`, not fully `DONE`.

## 14. Test and CI requirements

The product is based on the Penpot-native architecture (Clojure backend, ClojureScript/React frontend, shared common module, Rust/WASM renderer, ClojureScript/Node exporter). Do not assume the previous experimental React/Go rewrite is the active runtime. Test entry points and actual dependency versions must come from the current source, not a historical handover alone.

Current development uses non-Docker tests where feasible. Docker build and production qualification are deferred, not permanently waived. Never run Docker or use shared runtime services without the applicable task authorization. An unavailable dependency should be documented with the exact missing prerequisite rather than secretly installing privileged packages or changing host-wide settings.

Test evidence includes base/candidate SHA, command, environment, exit code, pass/fail/skip counts, relevant logs with sensitive values removed, and limitations. A test not run must be labeled `NOT RUN`; a historical result must be labeled historical. Regression tests must fail before the fix where feasible, pass after it, and verify negative behavior. Do not weaken assertions to manufacture a pass. If a historical defect does not reproduce, return actual evidence and do not invent a fix.

The existing repository contains CI workflows and test suites, but QA-001 found most existing push triggers target upstream `develop`/`staging` and many workflows depend on containers or specialized runners. The proposed future CI should explicitly target `development`, use least-privilege tokens, deterministic required checks, independent review and reliable failure for missing, skipped unexpectedly, stale or failed required jobs. Qualify actual check names and runner behavior before enabling them as required. The PO or authorized administrator must configure and verify the ruleset; the agents do not modify repository settings in ordinary development. PR-only protection, no force-push/delete, stale-review dismissal and conversation resolution are recommended enforcement goals, not already-proven facts.

## 15. Security, workspace boundaries and runtime separation

The repository is public. A push to an agent branch or a draft PR is publication, even before merge. Use the clean root, not legacy or rejected source snapshots. Do not publish historical refs, private reviewer artifacts, host configuration, logs, database dumps, tokens, SSH material, private TLS keys, personal information or proprietary content. `.gitignore` is not a security control for already tracked files. Inspect candidate content and staged files before push; use scoped secrets checks and report redacted counts/status only.

QA-001 reported positive clean-root scans but historical-ref findings and incomplete license/privacy/scanner provenance review. These are separate issues; do not claim the entire public repository is clean. Suspected real credentials require confidential triage, revocation/rotation where appropriate, and exposure assessment. Do not paste raw secret values into chat or public PRs. Full publication/security clearance is not established by this workflow.

Maintain independent runtime resources for parallel work: distinct database names and credentials, service ports, temp/cache/output directories, browser profiles, and storage roots when relevant. Do not connect to, migrate, reset or kill the PO's or other agent's services. Use synthetic fixtures; verify the target of any destructive test or cleanup. Use only scoped credentials and authorized network destinations. Never print tokens or read unrelated host files.

A workspace path check is a procedural safeguard, not OS-level enforcement. If actual unauthorized access or possible cross-workspace contamination occurs, stop the affected operation, preserve evidence without exposing sensitive data, notify the PO/CTO and resume only under a bounded approved recovery. Do not test the security boundary by probing the real PO checkout, peer workspace or actual secrets. Any authorized boundary qualification must use synthetic canaries. Avoid host-wide installation, permission changes and sandbox bypasses unless separately authorized.

## 16. Failure and recovery rules

| Situation | Required action |
| --- | --- |
| Incorrect path, branch, remote or upstream | Stop, report expected/actual identity; never repair by blind checkout or remote rewrite |
| Dirty worktree before new task | Preserve and classify changes; commit only authorized paths or request disposition; do not discard |
| Network/fetch failure | Stop before new integration; retry through the approved network route; do not assume cached refs are current |
| Own remote branch divergence or non-fast-forward rejection | Fetch, inspect both sides, preserve local work; coordinate recovery; no force-push |
| Central ref unexpectedly rewritten or unrelated | Stop; report SHA and ancestry; no `--allow-unrelated-histories` |
| Textual/semantic conflict | Follow Section 10; resolve deliberately, retest or escalate |
| Failed or missing test | Diagnose and fix within scope, or report blocker; never report PASS without evidence |
| PR head/base changes during review | Reconcile, retest and obtain current review |
| Security or privacy finding | Stop publication, notify privately, remediate and obtain appropriate GO |
| Regression after merge | Open scoped correction or revert PR with review and tests; no history rewrite |
| Peer agent still active when central advances | Safe checkpoint, merge central, retest; do not overwrite peer work or demand instant exact equality |
| Accidental wrong-branch commit or push | Stop and preserve exact SHA and evidence; PO/CTO coordinates safe recovery; never hide with destructive commands |

The initial synchronized root and legacy refs are preserved as provenance. No normal recovery involves deleting historical branches or rerunning the one-time bootstrap. For accepted changes that must be rolled back, prefer a reviewed `git revert` (select the correct parent for a merge revert only after verifying it) or a minimal corrective PR. Never rewrite central history to conceal defects.

## 17. Task status and Definition of Done

```text
SPEC_READY
  -> EXECUTION_AUTHORIZED
  -> BASE_SYNCED
  -> IMPLEMENTING
  -> LOCAL_TESTED
  -> PR_OPEN
  -> CHANGES_REQUESTED (if needed, return to IMPLEMENTING)
  -> INDEPENDENT_REVIEW_APPROVED
  -> PO_APPROVED / APPLICABLE_GATES_PASSED
  -> MERGED_TO_DEVELOPMENT
  -> POST_MERGE_SYNC_VERIFIED
  -> DONE

Any stage -> BLOCKED | REJECTED | SUPERSEDED | INCIDENT_HOLD
```

A task is fully DONE only when the approved scope is implemented (or an evidence-backed non-implementation disposition is accepted), relevant tests and applicable integration gates are satisfied, independent review and PO approval are recorded, any code changes are merged into `development`, and synchronization is verified. For a discovery/audit with no source changes, the accepted report and verified baseline identity constitute its deliverable; do not create an empty PR merely to satisfy the implementation lifecycle.

An implementation task that is `LOCAL_TESTED`, `PR_OPEN`, `PR READY`, or `MERGED / SYNC PENDING` is not fully done. In parallel work, an active peer's `CONTAINS_CENTRAL_ACTIVE` receipt documents integration of the accepted central state without asserting exact equality. Exact convergence is verified once all active work is integrated and both branches are idle.

## 18. Standard task delivery report (copy and complete)

```text
LOGOS — ENGINEERING DELIVERY
Task ID / title:
Agent / reviewer:
Workspace / branch:
Authorization reference:
Status: IMPLEMENTED / PR READY | CHANGES REQUESTED | BLOCKED | MERGED / SYNC PENDING | DONE

BASE AND SYNCHRONIZATION
Initial accepted development SHA / tree:
Latest fetched development SHA:
Candidate HEAD SHA / tree:
Ahead/behind vs central:
Working tree status:
Central ancestry check:
Own remote branch SHA after push:

IMPLEMENTATION
Scope completed:
Exact changed files / symbols:
Behavior and contract changes:
Non-goals preserved:
Dependencies / compatibility / migration impact:
Conflict paths and resolution (or none):

VALIDATION
Test command | environment | exit code | passed/failed/skipped | SHA:
Static checks / diff checks:
Publication-sensitive scan scope and result (redacted):
Historical results vs current results:
Not run / failures / remaining limitations:

INTEGRATION
PR URL / number:
Base / head branch:
Reviewed exact head SHA:
Independent reviewer verdict and findings:
PO merge approval / applicable CI status:
Accepted development SHA and tree (only after actual merge):
Deepseek sync receipt:
GapGPT sync receipt:
Next action / blockers:
```

Only fill fields supported by actual evidence. Use `NOT RUN`, `NOT VERIFIED`, `PENDING`, or `N/A` as appropriate. Do not invent a commit or approval. Keep evidence concise but sufficient for another engineer to reproduce the conclusion.

## 19. Quick daily reference

```text
1. Verify your own workspace, branch, upstream and canonical remote.
2. Fetch your remote branch and origin/development.
3. Reconcile own remote branch; merge latest accepted development.
4. Record base SHA/tree; implement only the authorized task.
5. Test, inspect diff, scan candidate, commit scoped work.
6. Fresh fetch + merge development; resolve conflicts and retest.
7. Push only your assigned branch; create/update PR to development.
8. Independent review + applicable checks + PO approval.
9. PO/authorized integrator merges PR with a regular merge commit.
10. BOTH agents fetch and merge accepted development at a safe checkpoint.
11. Push synchronized own branches; verify SHA/ancestry and report.
12. Begin the next authorized task from latest accepted development.
```

**Never:** operate in the original Logos or the other agent's clone; use old `main` as the development base; merge unreviewed peer work directly; blindly resolve conflicts with ours/theirs; force-push, hard-reset or clean away active work; directly push central; self-approve; publish secrets; claim tests, security, merge or synchronization without evidence.

## 20. Document maintenance and adoption

Recommended distribution: give the same document to both agents and the CTO, and, if the PO authorizes a repository documentation change, store it at `docs/engineering/LOGOS_DUAL_AGENT_DEVELOPMENT_WORKFLOW.md` via a normal reviewed PR. LOGOS-GOV-001 installs this single reference together with the amended root `AGENTS.md` through a PO-operated policy PR; do not independently commit duplicate or conflicting copies from both branches. A newer approved revision should update this document and record the reason, not create competing workflow rules.

This specification was prepared from the PO-directed two-clone workflow, the successful one-time synchronization receipt, prior governance/handover documents, SD-001/QA-001 and the recorded P0-052 PR review. The recommended merge-commit strategy, one active task per persistent branch, precise synchronization receipts and manual gate handling are operational clarifications introduced here to make the chosen topology reliable. No GitHub settings, branch tips, local workspaces or security gates were changed by writing this document. Current live status must always be checked before execution.

**End of document.**
