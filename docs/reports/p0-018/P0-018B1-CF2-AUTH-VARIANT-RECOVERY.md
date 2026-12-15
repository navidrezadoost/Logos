# P0-018B1-CF2 — Native Merge Authorization & Variant Correctness Recovery

- Branch: `logos/p0-018b1-cf2-auth-variant-recovery`
- Worktree: `/tmp/logos-p0-018b1-cf2`
- Baseline: `c46d9a90f3` (P0-018B1-QA3 adversarial acceptance)
- Status: **COMPLETE** for the R1 authorization TOCTOU defect and the M1
  variant-structure defect. Stage B (R1) and Stage C (M1) are implemented, all
  six QA3 baseline suites are green, and eleven new CF2 recovery tests pass.

This report covers the CTO-ordered P0-018B1-CF2 pass. It fixes two defects found
during the IR1 review: an authorization time-of-check/time-of-use (TOCTOU)
window on the merge path (R1), and a variant-structure correctness gap when a
plain source edit is merged over a target-side variant member (M1).

Scope note: this pass **only** changes the merge engine and its recovery
tests. No schema, RPC contract, feature flag, or migration changes.

---

## 1. What was wrong

### R1 — authorization TOCTOU on the merge path

The merge verifies the caller's edit authority (`check-edition-permissions!`)
**before** it takes the deterministic file advisory locks. The Organization
Project grant writer (`update-logos-organization-project-grant`) serializes on
the **Project row** lock, which the merge does not hold. A demotion that commits
while the merge waits for the file advisory locks is therefore never re-observed
by the merge, and the merge proceeds on stale authority. The same gap exists in
the approved-review execution path (`merge-approved-review`), where the reviewer
role and the executor's edit authority are checked before the file locks.

### M1 — variant structure not kept valid on a plain-over-variant merge

The baseline (`2205138081`) already carried a partial M1 fix
(`merged-component-field`, `source-fields`/`target-fields`), so an independent
target-only field edit was preserved. The remaining defect: when a **plain**
source edit is merged over a component that the **target** turned into a variant
member, the merge did not reconcile the variant container:
- the root/main-instance and its variant container were not renamed to the
  effective `path / name`,
- the root `:variant-id`/`:variant-name` were not derived from the effective
  variant binding,
- the `:mod-component` op could clear or fail to keep the target-only variant
  metadata.

The result was an invalid variant structure that the merge rejected fail-closed
with `:merge-invalid-result` (referential integrity: `variant-main-bad-variant-name`,
`variant-container-bad-name`, `:invalid-parent`). A merge that could succeed
cleanly was being refused.

## 2. Root causes

### R1 (`logos_branches.clj`, `logos_branch_reviews.clj`)

- The permission check runs before the advisory locks and is never re-run under
  a lock that the grant writer also takes. The advisory file lock orders merges
  against each other and against `update-file`, but not against the grant
  writer, which locks the Project row.

### M1 (`logos_branches.clj`)

- `component-merge-ops` computed the variant binding only from the **source**
  component (`main-instance-variant-values`), so a target-only variant was not
  considered. When the source was a plain component, no variant reconciliation
  ran at all, leaving the target's variant container and root in a half-valid
  state after the root rename/subtree apply.

## 3. The fix

### 3.1 R1 — re-check authority under the Project row lock (Stage B)

`backend/src/app/rpc/commands/logos_branches.clj`:
- New public `sql:lock-project-row-for-merge` — the same `FOR UPDATE OF p` on
  the Project row the grant writer holds (identical predicate to
  `sql:lock-organization-project` in `projects.clj`).
- New private `recheck-edit-authority-under-lock!` — resolves the Project for
  the file; when it is an Organization Project, takes the Project row lock, then
  re-runs `files/check-edition-permissions!`.
- Called in `merge-logos-branch-tx` immediately after the file advisory locks.

`backend/src/app/rpc/commands/logos_branch_reviews.clj` (`merge-approved-review`):
- After the file advisory locks, locks the target Project row, re-runs the
  executor's edit check (`check-edit!`), and re-checks the reviewer's management
  eligibility (`:review-reviewer-ineligible`), all under the lock.

Lock order becomes **file advisory (sorted) → Project row**. The grant writer
takes only the Project row; it never waits on a file or review lock, so no
wait-for cycle exists (see §6).

### 3.2 M1 — reconcile the effective variant binding (Stage C)

`backend/src/app/rpc/commands/logos_branches.clj`:
- Removed `main-instance-variant-values` (source-only).
- New `effective-variant [s-comp t-comp]`: source variant metadata wins;
  otherwise a target-only variant is preserved. Returns nil when neither side is
  a variant.
- `component-merge-ops` `"modified"` branch now computes, when the merged
  component is a variant member (`eff-variant` resolves and the container
  exists in `t-data`):
  - **container-op** — renames the variant container to the effective
    `path / name`,
  - **rename-op** — renames the root to the effective `path / name` (also when
    the source did not change path/name but the target made it a variant),
  - **variant-op** — sets the root `:variant-id` and `:variant-name`
    (from `ctv/properties-to-name`) against the **target** root, so a source
    change the subtree apply skips (the root is skipped) is still applied,
  - **`:mod-component`** — carries the effective `:variant-id`/`:variant-properties`
    so native `:mod-component` never clears them.
- Requires `[app.common.types.variant :as ctv]`.

A plain edit over a target-only variant now yields a **valid** variant structure
instead of `:merge-invalid-result`.

## 4. Tests

`backend/test/backend_tests/rpc_logos_cf2_recovery_test.clj` (11 tests):

- **M1-A** source rename + target-only variant addition: merge ok; component
  keeps the source name **and** the target `:variant-id`/`:variant-properties`;
  root/container carry `path / name`.
- **M1-B** source path change + target variant edit: component name kept, path
  applied, variant metadata kept, container and root both `"group / Button"`,
  root `:variant-id`/`:variant-name` correct.
- **M1-C** intentional variant removal: fail-closed or clean detach, never a
  half-variant.
- **M1-D** conflicting variant edits fail closed (target untouched).
- **M1-E** variant structure integrity after merge (bidirectional edges, names,
  variant-name, variant-id).
- **R1-A** direct merge: executor demoted during the lock wait is blocked.
- **R1-B** approved-merge executor demoted during the wait is blocked.
- **R1-C** reviewer role revoked blocks an approved merge.
- **R1-D** a valid merge that commits before revocation completes.
- **R1-E** a rejected merge preserves the target state.
- **R1-F** two independent merges complete without deadlock.

Fixture note (test-only): `make-variant!` was corrected to also update the
page-root `:shapes` list when it re-parents the root under a new container.
Native `:set parent-id` does not touch the old parent's `:shapes`, so the target
file was structurally invalid before the merge started. The fix produces a valid
target the merge can accept; it does not weaken any assertion.

## 5. Test results (real backend, dedicated databases)

Every suite runs against the real PostgreSQL/Valkey containers
(`logos-p013d-r1-postgres` :5544, `logos-p013d-r1-valkey` :6388). Counts are from
the final run after the §3 fixes.

| Suite | Focus | Tests | Assertions | Failures |
|-------|-------|-------|-----------|----------|
| P0-018B1 component merge | `rpc-logos-component-merge-test` | 47 | 277 | 0 |
| P0-018A native library merge | `rpc-logos-native-library-merge-test` | 11 | 74 | 0 |
| Real HTTP main-merge (clean DB) | `rpc-logos-main-merge-http-test` | 6 | 79 | 0 |
| QA2 conflict | `rpc-logos-qa2-conflict-test` | 3 | 34 | 0 |
| QA1 regression | `rpc-logos-qa1-regression-test` | 12 | 83 | 0 |
| QA3 adversarial | `rpc-logos-qa3-adversarial-test` | 11 | 64 | 0 |
| **CF2 recovery** | `rpc-logos-cf2-recovery-test` | 11 | 64 | 0 |

QA3 baseline total: **90 tests, 611 assertions, 0 failures** (unchanged).
With CF2: **101 tests, 675 assertions, 0 failures.**

Environment note: `rpc-logos-main-merge-http-test` builds its own runtime against
`PENPOT_P013C_HTTP_DATABASE_URI` (default `penpot_p013c_http`) and asserts the
migration ledger matches this worktree's registry. The shared `penpot_p013c_http`
DB had been advanced to `0167-add-logos-design-system-release` (182) by another
branch, so `isolated-runtime-identity` failed there with 180-vs-182. On a fresh
database the suite is **6/79 green**; this is environment contamination, not a
code regression (CF2 adds no migrations).

## 6. Lock scope / deadlock / retry assessment (Stage E)

- **Lock keys:** merge takes file advisory locks (sorted by string) then the
  Project row; the review path also takes the review row first. The grant writer
  takes only the Project row.
- **Order:** review row → file advisory → Project row. The grant writer has no
  file or review lock, so it can never be the "second" party in a cycle with a
  merge. Two merges on different files lock disjoint advisory keys and disjoint
  Project rows. Two merges on the same file serialize on the shared file lock
  before reaching the Project row.
- **Result:** no wait-for cycle; R1-F (two independent merges) completes with no
  deadlock in practice.
- **Retries:** none needed. The re-check fails closed on lost authority; the row
  lock is a serialization point only and is released at commit.

## 7. Safety posture

- **No push, no merge, no cross-branch merge, no deploy, no live migration, no
  production activation, no cherry-pick, no P0-019B integration.** All commits
  are local; the operator pushes from their own shell.
- No remote was modified. IR1 (`p0-018b1-ir1`), the Publishing Revocation QA
  branch, SF1 (`p1-004b2-sf1`), the primary checkout, the QA3 worktree, and the
  P0-019B audit worktree were not touched. CF2 was not merged into the QA3
  source branch.
- `CHANGES.md` was not edited.
- Every QA3 negative control, the protected-Main refusal, the approval
  rejection, the rollback atomicity check and the QA reset guard remain green
  and unchanged.

## 8. Commands (reproducible)

Postgres + Valkey containers as above. From `backend/`:

```sh
export JAVA_HOME=/usr/lib/jvm/java-27-openjdk
export PATH=$JAVA_HOME/bin:$PATH
export JAVA_CMD=$JAVA_HOME/bin/java
export PENPOT_TEST_DATABASE_USERNAME=penpot PENPOT_TEST_DATABASE_PASSWORD=penpot
export PENPOT_TEST_REDIS_URI="redis://127.0.0.1:6388/9"

# QA3 baseline (component / native library)
PENPOT_TEST_DATABASE_URI="postgresql://127.0.0.1:5544/penpot_cf2" \
  clojure -Sthreads 1 -M:dev:test --focus backend-tests.rpc-logos-component-merge-test
PENPOT_TEST_DATABASE_URI="postgresql://127.0.0.1:5544/penpot_cf2" \
  clojure -Sthreads 1 -M:dev:test --focus backend-tests.rpc-logos-native-library-merge-test

# QA1 / QA2 / QA3 / CF2 (destructive reset allowed on a dedicated QA DB)
for ns in rpc-logos-qa1-regression-test rpc-logos-qa2-conflict-test \
          rpc-logos-qa3-adversarial-test rpc-logos-cf2-recovery-test; do
PENPOT_TEST_DATABASE_URI="postgresql://127.0.0.1:5544/penpot_cf2_qa1" \
  PENPOT_QA_ALLOW_DESTRUCTIVE_RESET=true \
  clojure -Sthreads 1 -M:dev:test --focus backend-tests.$ns
done

# Real HTTP (own runtime + fresh DB)
PENPOT_P013C_HTTP_DATABASE_URI="postgresql://127.0.0.1:5544/penpot_cf2_http_isolated" \
  PENPOT_P013C_HTTP_DATABASE_USERNAME=penpot PENPOT_P013C_HTTP_DATABASE_PASSWORD=penpot \
  PENPOT_P013C_HTTP_REDIS_URI="redis://127.0.0.1:6388/14" \
  clojure -Sthreads 1 -M:dev:test --focus backend-tests.rpc-logos-main-merge-http-test
```

## 9. Acceptance recommendation

The R1 authorization TOCTOU and the M1 variant-structure defect are fixed. All
six QA3 baseline suites are green (90/611) and the eleven CF2 recovery tests
pass (11/64). Recommendation: **accept P0-018B1-CF2 as COMPLETE**, pending
operator push and CTO sign-off.
