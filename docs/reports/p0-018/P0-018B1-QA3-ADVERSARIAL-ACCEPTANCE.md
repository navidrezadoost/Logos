# P0-018B1-QA3 — Adversarial Acceptance Report

- Branch: `logos/p0-018b1-qa3-regression`
- Worktree: `~/logos-wt/p0-018b1-qa3`
- Baseline checkpoint: `e7bc1cffde` (P0-018B1 CF1-R1)
- Status: **COMPLETE** — new coverage is executable and green; no P0 defect was
  found; C-05 `source-only` is confirmed an internal detail.
- Controls honoured: no push, no merge, no deploy, no live DB migration, no
  production flag change. The primary checkout and other worktrees are
  untouched.

This report covers the third independent quality pass, QA3, ordered by the
CTO after accepting the Gemini QA transfer. QA3 does not redefine P0-018B1
acceptance. It preserves the prior evidence, fills coverage that QA1 and QA2
left out, audits the C-05 contract meaning, and runs adversarial security and
transaction checks. It reuses the shared fixtures and the guarded QA database
reset from QA1.

---

## 1. Transfer and ancestry inventory

QA3 was branched from the CF1-R1 checkpoint `e7bc1cffde`. The Gemini QA1 and
QA2 branches exist and their files are present on the base:

| Evidence | Branch / file | State |
|----------|---------------|-------|
| QA1 regression | `rpc_logos_qa1_regression_test.clj` | present, 12 deftests |
| QA2 conflict   | `rpc_logos_qa2_conflict_test.clj` | present, 3 deftests |
| QA1/QA2 fixtures | `logos_merge_fixtures.clj` | present, 45 defns |
| QA1 branch tip | `gemini-p0-018b1-qa1` (`3fdefb77df`) | intact |
| QA2 branch tip | `gemini-p0-018b1-qa2` (`eb20160c49`) | intact |

The only difference between this worktree and the QA1 branch is the documented
change from an opaque token assertion to the D4 itemized assertion, which the
CF1-R1 checkpoint already carried. Nothing was rewritten.

---

## 2. Coverage audit (findings first)

The prior suites already prove:

- C-13: `conflicting-variant-member-blocks-whole-set` (P0-018B1) — one blocked
  variant member promotes the whole set to `conflict`.
- T-07: `token-same-token-edited-both-sides-is-conflict` (P0-018B1) — the same
  token edited on both sides is a `conflict`.
- C-07 edit/delete with a sibling target edit, and the C-05/C-06 field-scoped
  behaviour.

Both C-13 and T-07 assert the *classification* and that the merge *errors*.
Neither asserts that the **target branch is left unmutated**, which is the
atomicity property a reviewer actually depends on. QA3 adds that.

Other gaps found and now covered:

- D4 positive: a co-added base token and alias, and an edit that points a token
  at a newly added sibling, both resolve and apply.
- D4 negative: an alias to a token that exists nowhere is fail closed with
  `:d4-token-reference`.
- Competing sibling branches (branch vs branch, not branch vs Main) conflict.
- Source soft-delete of a component the target edited does not resurrect it.
- Project permission revocation blocks an already-approved merge.
- A stale review generation is refused.

Two cross-cutting checks were deliberately **not** added because existing
suites already prove them: approved-merge replay idempotency (QA2) and approval
invalidation after a later source change (QA1).

---

## 3. C-13 / T-07 contract mapping

| Case | Existing assertion | QA3 addition |
|------|--------------------|--------------|
| C-13 (`c-13-variant-member-conflict-leaves-target-unchanged`) | member A and B both `conflict`; merge errors | target branch `=` pre-merge snapshot; merge ledger empty |
| T-07 (`t-07-same-token-conflict-leaves-target-unchanged`) | token entry `conflict`; merge errors | target branch `=` pre-merge snapshot; merge ledger empty |

The QA3 atomicity check snapshots the target *after* the target-side edit and
*before* the merge, then asserts byte-for-byte content equality afterwards
(`:revn`, components, tokens, pages) and an empty `logos_branch_merge` table.

---

## 4. New coverage (executable, green)

`rpc_logos_qa3_adversarial_test.clj` — 11 tests, 64 assertions.

| # | Test | What it proves |
|---|------|----------------|
| 1 | `c-05-independent-edits-preview-and-merge-keep-both` | preview keeps both field edits, counts stay accurate, both survive the merge |
| 2 | `c-05-approval-gate-accepts-appliable-preview` | the approval gate never reads `source-only`; an appliable change is approved and applied |
| 3 | `d4-co-added-alias-and-base-token-resolve-and-apply` | a co-added alias and its target both land on Main |
| 4 | `d4-edit-pointing-at-newly-added-sibling-resolves` | an edit that points at a co-added target resolves and applies |
| 5 | `d4-alias-to-nonexistent-token-is-fail-closed` | a reference to nothing is `unsupported`, approval refused, Main untouched, ledger empty |
| 6 | `t-07-same-token-conflict-leaves-target-unchanged` | T-07 atomicity on the target |
| 7 | `c-13-variant-member-conflict-leaves-target-unchanged` | C-13 atomicity on the target |
| 8 | `source-delete-vs-target-edit-is-conflict-no-resurrection` | a source soft-delete of a target-edited component never deletes the target |
| 9 | `competing-sibling-branches-on-same-component-conflict` | branch-vs-branch conflict, merge refused |
| 10 | `revoked-project-permission-blocks-approved-merge` | a revoked reviewer grant makes an approved merge `review-reviewer-ineligible`; Main unchanged |
| 11 | `stale-review-generation-is-refused` | a merge at a stale generation is `review-generation-stale`; Main unchanged |

---

## 5. C-05 semantic contract decision (Stage 3)

The question was whether the `source-only` label the engine emits when the
source edits one component field and the target edits another is a public
contract break or an internal detail.

Trace of every consumer of the preview change entries:

- `check-preview-approvable!` (`logos_branch_reviews.clj`, ~L451) refuses only
  on `status ≠ "ok"`, `:truncated?`, `:conflict > 0`, `:unsupported > 0`. It
  never reads `source-only` or `compatible`.
- `merge-logos-branch-tx` (`logos_branches.clj`, ~L3105-3121) applies the same
  rule.
- The apply engine (`library-merge-ops` and the token/object appliers) treats
  **both** `"source-only"` and `"compatible"` as winners (~L2382, L2784,
  L2879).
- `compare-object` already emits `"compatible"` at the shape level (~L1002).

So a `source-only` label that carries nothing but the source side is a safe
internal detail. The public contract that matters — "both independent edits
survive, nothing conflicts, the reviewer can approve" — is proven by tests 1
and 2. No amendment to the B0 engine is needed. QA3 therefore does **not**
change production; the finding is recorded for the CTO.

---

## 6. Component and token invariant results

All QA3 token and component tests ran green against the real engine with the
C-05/C-06 fixes and the D4 check in place. No new data-loss, resurrection,
dangling-reference, or half-merge path was found.

The prior incident report (§1-§6) already documented the engine defects that
C-05, C-06, QA1-D and QA2 fixed; QA3 confirms those fixes still hold under the
added adversarial cases.

---

## 7. Main security and transaction results

- Revoked reviewer grant: the merge re-checks `manager?` on the reviewer at
  execution time (`merge-approved-review`), so a revoked grant fails with
  `review-reviewer-ineligible`, not a silent merge.
- Stale generation: `merge-approved-review` compares `generation` with the
  stored review and raises `review-generation-stale`.
- Target atomicity: conflicting merges leave the target branch and the merge
  ledger byte-identical (tests 6, 7).
- No partial Main: every rejected path leaves the protected Main equal to its
  pre-merge snapshot (tests 5, 10, 11).

---

## 8. Red/green evidence

The first QA3 runs were red and exposed only **test-harness** mistakes, not
engine defects:

1. a compile error (a `reviewer` binding missing from one destructure);
2. a wrong RPC profile key (`::th/profile-id` instead of `::rpc/profile-id`)
   that made `merge-logos-branch` answer `authentication-required`;
3. a too-strict snapshot equality, because the live `TokensLib` object has no
   value equality, replaced by a stable DTCG-export projection;
4. a variant target-snapshot captured before the target edit, moved to after;
5. a `source-only` count asserted as `1` when the file legitimately reports
   `2` (a component entry and its object entry).

After those fixes every QA3 test is green. No assertion was weakened and no
production code was changed to match a test.

---

## 9. Full regression totals

All suites, run from `backend/` in this worktree, containers
`logos-p013d-r1-postgres` :5544 and `logos-p013d-r1-valkey` :6388:

| Suite | Focus | Tests | Assertions | Failures |
|-------|-------|-------|-----------|----------|
| P0-018B1 component/token merge | `rpc-logos-component-merge-test` | 47 | 277 | 0 |
| P0-018A native library merge | `rpc-logos-native-library-merge-test` | 11 | 74 | 0 |
| Real HTTP main-merge | `rpc-logos-main-merge-http-test` | 6 | 79 | 0 |
| QA2 conflict | `rpc-logos-qa2-conflict-test` | 3 | 34 | 0 |
| QA1 regression | `rpc-logos-qa1-regression-test` | 12 | 83 | 0 |
| **QA3 adversarial (new)** | `rpc-logos-qa3-adversarial-test` | **11** | **64** | **0** |

Total: **90 tests, 611 assertions, 0 failures.**

---

## 10. Commands (reproducible)

Postgres + Valkey containers as above. From `backend/`:

```sh
export JAVA_HOME=/usr/lib/jvm/java-27-openjdk
export PATH=$JAVA_HOME/bin:$PATH
export JAVA_CMD=$JAVA_HOME/bin/java
export PENPOT_TEST_DATABASE_USERNAME=penpot PENPOT_TEST_DATABASE_PASSWORD=penpot
export PENPOT_TEST_REDIS_URI="redis://127.0.0.1:6388/9"

# QA3 (destructive reset allowed on the dedicated QA database only)
PENPOT_TEST_DATABASE_URI="postgresql://127.0.0.1:5544/penpot_p018b1_qa3" \
  PENPOT_QA_ALLOW_DESTRUCTIVE_RESET=true \
  clojure -Sthreads 1 -M:dev:test --focus backend-tests.rpc-logos-qa3-adversarial-test
```

The other five suites use the same commands recorded in
`P0-018B1-CF1-R1-CORRECTNESS-RECOVERY.md` §8, on the databases
`penpot_p018b1` (B1/018A), `penpot_p018b1_http` (HTTP, port 34531),
`penpot_p018b1_qa2` and `penpot_p018b1_qa1`.

Formatting: `cljfmt 0.15.5` check clean on the new test file.

---

## 11. Risks and blockers

- None blocking. No P0 defect was found.
- The C-05 label question is answered: `source-only` is safe. If the CTO wants
  a future rename to `compatible` for clarity, that is an internal tidy, not a
  correctness fix; QA3 recommends leaving B0 as-is.

---

## 12. Recommendation

**COMPLETE.** QA3 coverage is executable, the prior and new suites are all
green, the C-05 decision is supported by the consumer trace, and no P0 defect
is open. Push and integration remain the operator's decision.
