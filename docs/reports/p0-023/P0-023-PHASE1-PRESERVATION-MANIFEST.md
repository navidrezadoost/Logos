# P0-023 Phase 1 — Preservation Evidence Manifest

Status: Phase 1 reconciliation complete. Evidence preserved, not recreated.
Branch: `logos/p0-023-backend-integration`
Integration base: `ff1dfedb1a22ba78a75b5b8b43103c2f721cf57c` (`development`)
Reconciled: 2026-12-12

This report inventories the preservation evidence that already exists for the
Logos repository, reconciles it against the live tree, and records the gaps
that the backend integration must respect. It does not recreate or delete any
bundle, backup, ref, or branch.

---

## 1. Git bundles (complete-history snapshots)

| Bundle | SHA256 | `git bundle verify` | Purpose |
|---|---|---|---|
| `logos-integration/bundles/logos-full-20261212-063915.bundle` | `80ffd5f40a828b4d345b4f13061a3ea602e66ef820e2887ebdfc592e6acedce0` | complete history | Full repository, all refs, taken 06:39 |
| `logos-integration/bundles/logos-dev-ff1dfedb-20261212-075204.bundle` | `da5f857c72055ec4c61d0639cd65eb4372bb35de62b18c4f5df5c3ecbd59427e` | complete history (`refs/heads/development` = `ff1dfedb`) | Frozen development base, taken 07:52 |

- `SHA256SUMS.txt` records the full bundle hash (`80ffd5f4…`). The dev bundle
  carries its own sibling `.sha256` (`da5f857c…`); both recomputed and match.
- Both bundles verify as complete history from the canonical repository.

## 2. Working-tree backup (`74f4e307`)

Directory: `logos-integration/backups/protected-74f4e307-20261212-063915/`

`sha256sum -c SHA256SUMS.txt` passes for all six members:

```
tracked-modifications.patch   f5ee3d12…   OK
staged.patch                  e3b0c442…   OK   (empty; SHA is the empty-file hash and IS listed)
untracked.tar                 9cc28775…   OK
modified-working.tar          04777c8a…   OK
untracked-list.txt            27901f59…   OK
modified-list.txt             545b6852…   OK
```

Note: the prior handover flagged `staged.patch`'s hash as missing from
`SHA256SUMS.txt`. On recheck the value `e3b0c442…` (empty file) IS present and
verifies. That gap is closed; no action needed.

## 3. Live-tree reconciliation against the backup

Canonical checkout: `/home/navidrezadoost/Documents/Github/Logos`
Branch `logos/ui-aurora-r1d1d2c-file-explorer` at `74f4e307`.

| Category | Backup (06:39) | Live (07:5x) | Drift |
|---|---|---|---|
| Tracked modified | 11 files | 11 files | none — `modified-list.txt` matches `git diff --name-only` exactly |
| Staged | 0 | 0 | none |
| Untracked | 115 | 116 | **+1** |

The single added untracked file:

```
docs/reports/P0-022A-DEVELOPMENT-INTEGRATION-PREFLIGHT-HALT.md
```

Everything else in the untracked set is byte-for-byte the backup list (no
removals, no renames). The 11 modified files are identical to the list:

```
docs/architecture/LOGOS_SOURCE_OF_TRUTH.md
frontend/playwright/ui/pages/WorkspacePage.js
frontend/playwright/ui/specs/toolbar.spec.js
frontend/src/app/main/data/workspace/drawing.cljs
frontend/src/app/main/ui/dashboard/grid.scss
frontend/src/app/main/ui/dashboard/placeholder.scss
frontend/src/app/main/ui/ds/foundations/assets/icon.cljs
frontend/src/app/main/ui/workspace/sidebar.cljs
frontend/src/app/main/ui/workspace/sidebar.scss
frontend/src/app/main/ui/workspace/top_toolbar.cljs
frontend/src/app/main/ui/workspace/top_toolbar.scss
```

## 4. Checkout-identity ambiguity (recorded, not resolved destructively)

The preflight report `P0-022A-DEVELOPMENT-INTEGRATION-PREFLIGHT-HALT.md` was
written into the canonical checkout that the operator calls "protected". That
checkout is not a clean protected tree: it is a dirty working tree on the
`logos/ui-aurora-r1d1d2c-file-explorer` branch with 11 modified and 115
untracked files, sharing the same `.git` as every Logos worktree. The report is
untracked, so it is preserved (not deleted, not stashed) and captured in the
`untracked.tar` / live list above.

Consequence for the integration: the canonical checkout must not be used as
the integration target. Integration proceeds in an isolated worktree on
`logos/p0-023-backend-integration`. The P0-022A report stays where the operator
put it until the operator moves it.

## 5. Refs inventory

| Ref namespace | Count | Notes |
|---|---|---|
| `refs/preservation/unreachable/*` | 170 | Every commit `git fsck --unreachable` once listed is pinned under a preservation ref, so no object can be garbage-collected |
| `refs/archive/*` | 9 | Conditional, hold, not-verified, and rejected lineages (see below) |
| `refs/heads/logos/*` | 180 | Task lineages; 128 carry a dedicated worktree |

`git fsck --unreachable` now reports 3 commits (down from the pre-preservation
backlog); the preservation refs make the important histories durable. The
remaining 3 are transient and re-inventoried in Phase 4.

### Archive refs

```
refs/archive/conditional/ht1-f3
refs/archive/conditional/ht1-f5-f1
refs/archive/conditional/rc0-integrated
refs/archive/conditional/reg-s2
refs/archive/conditional/sb1-backend-security
refs/archive/hold/pub-f1
refs/archive/not-verified/move-d01-f1-v1
refs/archive/rejected/cf7-f4-f2
refs/archive/rejected/cf4-8ad9db4b57   <- created in this phase
```

## 6. Rejected CF4 candidate — explicit exclusion

The reviewed candidate `8ad9db4b57` (branch
`logos/p0-018b1-cf4-team-revocation-serialization`) was rejected: its
`FOR SHARE OF p` Organization-only Project lock left the standalone A4/B6
window open. P0-023 Phase 2 does not reuse that commit. To make the exclusion
durable and visible to any later lineage compare, it is pinned under
`refs/archive/rejected/cf4-8ad9db4b57`.

The Phase 2 fix is a fresh rewrite in `logos_branches.clj`,
`logos_branch_reviews.clj`, and `teams.clj` (see the Phase 2 report), not a
cherry-pick of `8ad9db4b57`.

## 7. Lineage map feeding Phase 3

180 `logos/*` branches. Classification used for integration (point-in-time,
counted at reconciliation; the exact Phase 3 set is recorded in the Phase 3
report):

- INTEGRATED (already an ancestor of `development`): 24
- DIVERGED (needs explicit integration or exclusion): 156

Full per-branch classification was produced during preflight
(`/tmp/lineage_rel.txt`, `/tmp/logobranches.txt` in the operator session); it
is a working aid, not a committed artifact. Phase 3 records the exact set it
integrates.

No single existing branch contains the CF4 fix (`c511fbbd02`) together with
CF7-F3 (`02620c1514`) and the publishing lineage (`40414b719f`); the integration
composes them.

## 8. Known Phase 3 blockers discovered in Phase 1

1. **Migration number collision `0166`/`0167`.** Two lineages use the same
   numbers:
   - Design System lineage (`40414b719f`, PUB-F1-IR1, on hold): `0166-add-logos-design-system-registry.sql`,
     `0167-add-logos-design-system-release.sql`.
   - R1/R2 lineage (`logos/v1-r1r2-design-review-handoff`, from `952d605f`):
     `0166-add-logos-branch-review-comments.sql`, `0167-add-logos-branch-handoff.sql`.
   The integration must renumber one side before both land. This is a hard
   blocker for any combined migration set.

2. **Publishing (SF2/PUB-F1) is on hold** (`refs/archive/hold/pub-f1`). Its lock
   interaction with the CF4 Project-row lock is deferred until the publishing
   lineage is brought in and reviewed.

3. **Two pre-existing test failures** unrelated to P0-023 (confirmed on the
   frozen base): `rpc_project_test/test-deletion` (line 224) and
   `rpc_logos_branch_reviews_http_test/isolated-runtime-identity` (a port/DB
   /migration-step environment guard). They are recorded here so Phase 4 does
   not attribute them to the integration.

---

## Preservation verdict

All preservation evidence is intact and verified:

- 2 complete-history bundles, hashes match.
- Working-tree backup verifies member-by-member.
- Live tree drift is exactly one untracked file (P0-022A report); the 11
  modified files are unchanged.
- 170 preservation refs and 9 archive refs pin the designed histories.
- Rejected CF4 candidate `8ad9db4b57` is now explicitly archived as rejected.

No evidence was recreated or deleted; the existing evidence is sufficient and
its scope simply predates the P0-022A report, which is noted above.
