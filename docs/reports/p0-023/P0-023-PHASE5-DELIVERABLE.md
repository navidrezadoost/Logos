# P0-023 Phase 5 — Deliverable

Status: Integration deliverable complete. Verified on fresh native infrastructure.
Branch: `logos/p0-023-integration-cf7f3`
Frozen SHA: `13d7029b7fe4105136de56df478abac4a868636d` (pre-final-commit; the
final commit adds only this report, so the code SHA is the one below)

The code-bearing SHA to verify is the parent of the report commit:
**`13d7029b7fe4105136de56df478abac4a868636d`** — CF7-F3 base plus R1/R2 plus
the IR2 witnesses plus the Phase 1 manifest and Phase 3 report.

---

## 1. Lineage

| Point | SHA | Note |
|---|---|---|
| `development` frozen base | `ff1dfedb1a22ba78a75b5b8b43103c2f721cf57c` | Phase 1 target |
| CF7-F3 integration base | `1aaf624d098e22010005a7dbff404d5e51089c3a` | security base |
| Branch point from development | `74f4e307977f132f3b06fa011bd5abe4c92281b9` | CF7-F3 ancestry |
| Integration head (code) | `13d7029b7fe4105136de56df478abac4a868636d` | frozen for verification |

## 2. Branch contents above CF7-F3

`10c6006ceb` R1 design-review binding (`0166`, `comments.clj`, reviews).
`b4a672e228` R2 developer handoff (`0167`, reviews).
`2883104b45` R1 acceptance record.
`c04807a40e` R2 acceptance record.
`77e0270c0b` GapGPT IR2 witness suite on the CF7-F3 base.
`625f216ad6` Phase 1 preservation manifest.
`13d7029b7f` Phase 3 backend integration report.

## 3. Diff summary (CF7-F3 -> integration head)

```
backend/src/app/migrations.clj                     |   8 +-
.../sql/0166-add-logos-branch-review-comments.sql  |  19 +
.../sql/0167-add-logos-branch-handoff.sql          |  64 ++
backend/src/app/rpc/commands/comments.clj          |  17 +-
.../src/app/rpc/commands/logos_branch_reviews.clj  | 309 ++++++++
.../rpc_logos_branch_reviews_test.clj              | 266 +++++++
.../rpc_logos_cf4_ir2_standalone_test.clj          | 780 +++++++++++++++++++++
.../p0-023/P0-023-PHASE1-PRESERVATION-MANIFEST.md  | 186 +++++
.../p0-023/P0-023-PHASE3-BACKEND-INTEGRATION.md    | 136 ++++
.../v1/LOGOS-V1-R1-DESIGN-REVIEW-ACCEPTANCE.md     | 103 +++
.../v1/LOGOS-V1-R2-HANDOFF-ACCEPTANCE.md           |  84 +++
11 files changed, 1968 insertions(+), 4 deletions(-)
```

Production code (excludes tests and docs): 5 files, +413 / -4.

## 4. Migrations

Applied in order after CF7-F3's `0165`:

- `0166-add-logos-branch-review-comments` (R1)
- `0167-add-logos-branch-handoff` (R2)

Verified on a fresh cluster: the `migrations` table records both applied
`main` steps. The on-hold Design System/publishing lineage still numbers its
own `0166`/`0167`; it must renumber to `0168`/`0169` when brought in.

## 5. Tests and results

Run on a **fresh** PostgreSQL 18.7 cluster (new `initdb`, port 5556) and a
**fresh** native Valkey 9.1.2 (port 6386). No Docker.

| Suite | Tests | Assertions | Failures |
|---|---|---|---|
| CF4 IR2 + team-revocation + branch-reviews | 54 | 364 | 0 |
| CF7-F3 auth/deadlock/ir0/lock-order + main-merge | 33 | 212 | 0 |
| branches + team + file + main-merge-http | 172 | 1313 | 0 |
| **Total** | **259** | **1889** | **0** |

Additional stability runs of the IR2 suite alone (dev cluster and fresh
cluster): each 17 tests, 120 assertions, 0 failures.

## 6. Security findings

1. **CF4 standalone revocation race — closed by CF7-F3.** The reviewed
   candidate `8ad9db4b57` left the standalone A4/B6 window open (its
   `FOR SHARE OF p` lock was Organization-only). CF7-F3 locks the Project row
   for both Organization and standalone Projects before the under-lock
   recheck, and gives every file mutation a File->Project lease. The GapGPT
   A4 and B6 witnesses pass on CF7-F3, proving the window stays closed under
   both orderings.
2. **Every file mutation serializes on the Project lock** on this base: move,
   rename, and soft delete take the lease, so none can commit inside a merge
   or cleanup window. I2/I3 assert the block-then-release behavior.
3. **Phase 2's standalone code is superseded, not carried.** It targeted the
   same protection CF7-F3 already provides. Its value is the IR2 witness suite
   kept here as independent proof.

No new security regression found on the integrated base.

## 7. Gap matrix

| Gap | Source | Status |
|---|---|---|
| CF4 standalone race (A4/B6) | CF4 / GapGPT IR2 | Closed on CF7-F3; witnesses pass |
| `0166`/`0167` migration collision | Phase 1 §8.1 | Resolved: R1/R2 owns them |
| Publishing / Design System lock interaction | Phase 1 §8.2 / `40414b719f` | Deferred (on hold, `refs/archive/hold/pub-f1`) |
| Publishing renumber to `0168`/`0169` | this phase | Deferred with the on-hold lineage |
| `rpc_project_test/test-deletion` failure | pre-existing | Not attributable; confirmed on frozen base |
| `rpc_logos_branch_reviews_http_test/isolated-runtime-identity` | pre-existing env guard (port 5544 / DB / migration step) | Not attributable; confirmed on frozen base |
| Phase 2 code commits `c511fbbd02`/`dd9f022b51` | Phase 2 | Superseded by CF7-F3; not carried |

## 8. Verification instruction for GapGPT

Verify the exact code SHA **`13d7029b7fe4105136de56df478abac4a868636d`**:

- Ancestry: `git merge-base HEAD ff1dfedb1a` is `74f4e307`.
- The IR2 witnesses A4 and B6 pass, and I2/I3 assert the File->Project lease.
- Migrations `0166` and `0167` apply cleanly after `0165` on a fresh DB.
- The three suites in §5 report the stated counts with zero failures.

Nothing was pushed. The branch and all evidence stay local for the operator to
push and for GapGPT to verify the exact SHA.
