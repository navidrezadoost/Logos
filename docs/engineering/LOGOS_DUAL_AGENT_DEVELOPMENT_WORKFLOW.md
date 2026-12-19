# LOGOS — Single-Branch Development Workflow

**Document ID:** LOGOS-DEV-WORKFLOW-002  
**Version:** 2.0.0  
**Effective date:** 2026-12-19  
**Approved by:** Product Owner  
**Status:** Active repository workflow  
**Canonical repository:** https://github.com/navidrezadoost/Logos  
**Only development branch:** `development`

> **Binding rule:** All Logos engineering work happens directly on the single shared `development` branch. There are no agent branches, task branches, integration branches, or PR-based development handoffs. Do not use the former dual-agent/persistent-branch workflow.

## 1. Branch policy

1. `development` is the only active working and integration branch for all project changes: product code, tests, documentation, scripts, migrations, CI configuration and engineering records.
2. Contributors coordinate work on this shared branch. Before editing, fetch and fast-forward the local `development` checkout to the latest `origin/development`; confirm the worktree is clean and record the starting SHA.
3. Commit directly to `development`. Push commits directly to `origin/development` after the applicable checks and scope review. No Pull Request is required for routine work.
4. Never create or use `deepseek_develop`, `gap_gpt_develop`, `task/*`, `feature/*`, `fix/*`, `integration/*`, or any other working branch. Do not create a replacement branch for a task.
5. The legacy `main` branch and historical refs are preservation-only. Do not develop on them, merge them into `development`, rewrite them, or delete them.
6. If the repository or a local clone is not on `development`, stop and report the exact state. Do not create branches or perform a destructive checkout/reset to force compliance.
7. Do not force-push, amend published commits, rebase published history, reset the shared branch, or rewrite any remote history. Correct mistakes with new commits or a reviewed revert commit.
8. Do not change the default branch, GitHub settings, credentials, branch protection, secrets or repository permissions unless the PO explicitly authorizes that separate administrative action.

## 2. Shared-worktree coordination

Because all contributors share one branch, concurrent file edits can overwrite one another. Before starting:
- announce the task ID, exact files/directories, intended changes and expected duration in the project coordination channel;
- check whether another contributor is editing overlapping paths;
- avoid simultaneous edits to the same file; split work by disjoint files or wait for the active editor;
- never use a second clone or peer workspace as an alternate source of truth;
- do not discard, stash-pop over, reset, clean, or overwrite another contributor's uncommitted changes.

If another change lands while work is in progress, pause at a safe checkpoint, inspect the current diff, integrate only by normal fast-forward/pull when the worktree is clean, then continue. If the shared worktree is dirty or a conflict appears, stop and coordinate with the author; do not resolve by blindly choosing ours/theirs.

## 3. Task authorization and implementation

- The PO-approved product contract is `LOGOS_PRODUCT_DECISIONS_APPROVED.md`. It controls product semantics.
- The Persian architecture proposal is reference material only and remains explicitly unapproved. It does not authorize implementation where it adds behavior beyond the approved product contract.
- The CTO/technical coordinator defines task scope, dependencies, exact implementation instructions, tests and acceptance criteria. Contributors implement only the assigned scope.
- Before code changes, read `AGENTS.md`, `.serena/memories/critical-info.md`, affected module/core memories and relevant focused memories.
- Inspect actual source, migrations, RPCs and tests before designing changes. Do not treat proposed schema/API names as existing implementation.
- Use the native Penpot editor, document model and collaboration mechanisms. No parallel editor or second authoritative design store. No Docker-based development unless separately authorized.
- Schema changes must be additive, have a documented backup/restore and rollback plan, and be tested against synthetic data. Never modify live data or run destructive database operations without explicit permission.
- Feature flags for incomplete functionality default off. Security checks are server-authoritative; UI hiding is not authorization.

## 4. Validation and commit discipline

For each scoped change:
1. Confirm `git status --short`, branch name and starting SHA.
2. Review the full diff and ensure no unrelated or sensitive files are included.
3. Run focused unit, integration, formatting and lint checks for affected modules. Add negative authorization, revocation, stale-snapshot and concurrency tests where relevant.
4. Run broader checks when shared/common behavior or cross-module contracts change.
5. Record exact commands, environment, exit codes, test counts, skipped checks and limitations. A test not run is `NOT RUN`, never PASS.
6. Read `mem:workflow/creating-commits` before committing and run `./scripts/check-commit`. Never hand-edit `CHANGES.md`; follow its dedicated workflow.
7. Commit only scoped, validated changes directly on `development`. Do not amend a published commit.

Never pipe test output directly to filters. Redirect full output to a log first, then inspect it. Do not expose credentials, tokens, private keys, user data or unredacted logs.

## 5. Push and post-push verification

Before pushing, fetch the canonical remote and confirm the local commit is based on the latest remote `development`. If the remote has advanced, preserve local commits and integrate the remote using a normal merge; resolve conflicts deliberately and rerun affected tests. Do not force-push.

Push only `development`:

```bash
git push origin development
git ls-remote --exit-code origin refs/heads/development
git rev-parse HEAD
git status --short
```

Record and compare the remote SHA with the local HEAD. If they differ, stop and diagnose; do not retry with force. Verify the commit is visible on the canonical GitHub `development` branch.

## 6. Review and release

- PRs are not part of the development workflow. A task may receive a separate peer review of its commit/diff, but review does not require another branch or PR.
- The author must not describe their own change as independently reviewed. Record reviewer, exact commit SHA, findings and disposition when review occurs.
- CI checks, security review, migration restore evidence and browser acceptance remain mandatory where applicable. Direct development-branch workflow does not waive product acceptance or release controls.
- Development merge/push is not production deployment. Beta/production remain NO-GO until the release criteria and all approved product acceptance scenarios pass with evidence.
- If required CI or branch protection is unavailable, state that it is not technically enforced. Do not invent a passing check or silently bypass an active required check.

## 7. Recovery

- Wrong branch, unexpected remote SHA, dirty worktree, overlapping edits or suspected data loss: stop, preserve evidence and notify the PO/CTO.
- Published mistakes: use a corrective commit or reviewed revert commit. Never rewrite shared history.
- Security/privacy finding: stop publication, privately notify the PO/CTO and follow incident handling.
- Failed tests or incomplete evidence: fix within scope or mark BLOCKED; never claim DONE.
- No task is complete until its changes are on `development`, the exact remote SHA is recorded, applicable tests pass, and remaining limitations are stated.

## 8. Required delivery receipt

```text
LOGOS — ENGINEERING DELIVERY
Task ID / title:
Contributor / reviewer:
Branch: development
Base SHA:
Commit SHA:
Remote development SHA:
Changed files:
Behavior / scope:
Tests (command, exit code, pass/fail/skip):
Checks NOT RUN:
Security / authorization coverage:
Migration / rollback impact:
Review verdict and reviewer (or NOT REVIEWED):
Known risks / blockers:
Status: DONE | BLOCKED | PARTIAL
```

**End of active workflow.** This document supersedes the former dual-agent branch, persistent agent branch, task branch, PR integration and post-merge branch synchronization instructions.