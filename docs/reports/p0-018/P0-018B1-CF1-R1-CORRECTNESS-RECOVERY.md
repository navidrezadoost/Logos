# P0-018B1-CF1-R1 — Correctness Recovery Report

- Branch: `logos/p0-018b1-native-component-token-merge`
- Worktree: `~/logos-wt/p0-018b1`
- Corrected checkpoint: `b59cbeb1df` (Stage F, P0-018B1 slice)
- Status: **COMPLETE** for the two demonstrated correctness defects and the two
  Gemini QA defects; one modelled limitation is resolved fail closed and one
  contract row is documented as a proposed amendment (see §6).

This report covers the CTO-ordered recovery pass P0-018B1-CF1-R1. The pass
reopens the P0-018B1 acceptance tests that had been adjusted to the defective
behaviour and corrects the underlying engine. It does not redefine acceptance.

---

## 1. What was wrong

Two correctness defects and two QA-found defects were demonstrated against the
P0-018B1 checkpoint `b59cbeb1df`:

1. **C-05 data loss.** When the source edited one component field and the
   target edited a *different* field, the merge discarded the target edit. The
   source-side rename applied, but the target-side `:path` was overwritten by
   the source's `:path`. Both edits are independent and both must survive.

2. **C-06 misclassification.** When both sides edited the *same* field to
   different values, the preview reported the component `unsupported` (an
   opaque "cannot express" bucket) instead of a `conflict`. An incompatible
   edit to the same data is a conflict; hiding it under `unsupported` masks the
   real cause from the reviewer.

3. **QA1 defect (data integrity gap).** A newly added or edited source token
   whose value referenced a missing token, or a newly added theme that enabled
   a missing set, slipped through as `source-only` and would have landed a
   dangling reference on the target. D1/D2 only covered a rename/delete of an
   *existing* target asset, not added or edited source assets.

4. **QA2 defects (two), demonstrated against `7ca33312a8`.**
   - **Competing sibling edits:** the source and target each edited a different
     shape inside the same component subtree. It must be a conflict, not a
     silent `source-only` apply that discards one side.
   - **Source edit vs target soft-delete:** the target soft-deleted a
     component, the source edited (or added) it. Because a soft delete stows the
     subtree in `:objects`, the per-shape comparison saw the target side as
     unchanged and would have applied the source edit, resurrecting a
     component the target deliberately removed (or discarding the delete).

## 2. Root causes

### C-05 / C-06 (component merge, `backend/src/app/rpc/commands/logos_branches.clj`)

- Native `:mod-component` (`common/src/app/common/types/components_list.cljc`
  `mod-component` and its `process-change`) updates each field only when the
  field is present in the op (`some? name`, `some? path`). The previous engine
  emitted an op that **always** carried both `:name` and `:path`, taken from the
  source component. So a target-only `:path` edit was overwritten even though
  the source never touched it. This is the data-loss path.
- `component-op` decided the component kind from `subtree-dirty?`, which folded
  a genuine same-shape divergence (`conflict`) into the generic `unsupported`
  bucket. A root-shape conflict promoted the whole component to `unsupported`,
  so C-06 read as "cannot express" instead of "conflict".

### QA1 gap (token merge)

- `token-d-check` ran D1/D2/D3. All three only look at *renames or deletes of an
  existing target asset*. An added (or edited) source asset with a dangling
  reference was never validated against the library the merge would produce.

### QA2 edit-vs-soft-delete

- The delete check in `component-op` only fired when the *source* deleted. A
  target soft-delete left the subtree in `:objects`, so the per-shape
  comparison reported the target shapes unchanged, and a source edit read as
  `source-only`.

## 3. The fix (production, `logos_branches.clj`, `backend/src/app/rpc/commands/`)

### 3.1 Field-scoped component merge (C-05)

- `compare-component` now records the **unbounded** `:source-fields` and
  `:target-fields` for each changed component: the exact field set each side
  changed relative to base.
- `component-merge-ops` emits a `:mod-component` op that carries **only the
  fields the source changed** (`(contains? source-fields :name)` →
  `:name`, `(contains? source-fields :path)` → `:path`, variant fields when the
  source changed them). A field the source did not change is **omitted**, so
  the native op leaves the target's value in place. This is safe precisely
  because native `:mod-component` is `some?`-guarded per field.
- The main-instance root rename uses `merged-component-field`, which resolves
  the **effective** merged `:path` and `:name` (source value if the source
  changed it, else the target value, else base). So a target-only `:path` edit
  is folded into the renamed root name, keeping C2 (`root name == path / name`).
- `merge-ops` and `execute-merge!` now thread `t-data` through so the apply
  step can compute the effective merged fields.

Result: source-side rename **and** target-side path both survive
(`:name "Button source"`, `:path "group"`, root name `"group / Button source"`).

### 3.2 Conflict classification (C-06, competing siblings, edit-vs-delete)

`component-op` now computes `object-conflict?` (any subtree shape the two sides
diverge on) and `source-changed-content?` (a changed field or a changed subtree
shape). The new `cond` order checks, before the generic `subtree-dirty?`
fallback:

- `(and t-deleted (not s-deleted) source-changed-content?)` → `conflict`
  (source would resurrect or discard a target delete);
- `object-conflict?` → `conflict` (a genuine same-data divergence, including a
  competing sibling edit).

`unsupported` is now reserved for genuinely unexpressible work (dangling
`:shape-ref`, orphaned main instance, unsafe variant merges, opaque structural
ops), not for hidden conflicts.

### 3.3 Added-item referential integrity (QA1 gap)

New `d4-check` in `token-d-check` validates every source-applied token and
theme against the **effective merged library**:

- each applied source token's `{ref}` set (`cto/find-token-value-references`)
  must resolve against `effective-token-names` (target names − source deletes +
  source adds/renames);
- each applied non-deleted theme's `:sets` must resolve against
  `effective-set-names`.

A collision fails closed as `unsupported` with a precise reason
(`:d4-token-reference` / `:d4-theme-membership`). This is strictly stronger than
the old D1/D2, which only covered existing-asset rename/delete.

### 3.4 Opaque entries superseded

The opaque `file/:components` and `file/:tokens-lib` file entries are now
dropped whenever an itemized component/token entry exists (previously only when
*every* component entry was `source-only`). Keeping the opaque entry would add
a redundant `unsupported` that inflates the summary and hides a real
`conflict`. The itemized entry is the authoritative classification and carries
the same fail-closed status.

## 4. Tests

### 4.1 Restored and corrected acceptance tests (P0-018B0 contract)

`backend/test/backend_tests/rpc_logos_component_merge_test.clj`:

- **C-05** `component-field-a-and-field-b-both-kept`: reverts to the B0
  contract — both edits must survive. Asserts source-only, changed-keys ⊇
  `:name`, no conflict/unsupported; then after `merge!` asserts the merged
  component has `:name "Button source"`, `:path "group"`, and root name
  `"group / Button source"`. (The prior version pinned only the source side and
  documented the target data loss as expected — that is the defect this pass
  removes.)
- **C-06** `component-same-field-both-sides-is-conflict`: asserts `:kind
  "conflict"`, summary has `:conflict` and **not** `:unsupported`, and the
  merge errors.
- `conflicting-component-add-keeps-merge-fail-closed`: asserts the opaque
  `:components` entry is **absent** (superseded by the itemized conflict) and
  the merge stays fail closed.
- Two theme-edit tests (`token-theme-edit-previews-as-source-only`,
  `token-theme-edit-merges`) now seed a real second set before enabling it on
  the theme. Enabling a nonexistent set is, by design, fail closed (D4), so the
  fixture was corrected to a valid independent theme edit.

`backend/test/backend_tests/rpc_logos_native_library_merge_test.clj`:

- `component-change-fails-closed`: asserts the itemized `scope "component"`
  `unsupported` entry with the `:C2` hazard instead of the now-superseded
  opaque `file/:components` entry. Fail-closed controls (approval rejected,
  Main revn unchanged) retained.

### 4.2 Gemini QA incorporation

`logos_merge_fixtures.clj`, `rpc_logos_qa1_regression_test.clj`,
`rpc_logos_qa2_conflict_test.clj` were copied verbatim from the Gemini
branches (QA1 `3fdefb77df`, QA2 `eb20160c49`), run against the corrected engine,
and kept. Safety assertions (no ledger rows, unchanged Main snapshot,
`review-preview-unsupported`, QA reset guard, negative controls) are
**retained unchanged**.

Two QA1 assertions referenced the old opaque `file/:tokens-lib` bucket, which
the D1–D4 classification now supersedes. Per the directive they were updated —
and only they — to verify the **stronger** actual invariant:

- `malformed-token-missing-target-…`: now asserts the itemized `scope "token"`
  entry is `unsupported` with reason `:d4-token-reference` (was: opaque
  `file/:tokens-lib` unsupported).
- `malformed-token-invalid-theme-membership-…`: now asserts the itemized
  `scope "token-theme"` entry is `unsupported` with reason
  `:d4-theme-membership`.

Both retain the negative controls (no ledger rows, unchanged Main). The
section comment was updated to record why the opaque assertion was superseded.

## 5. Test results (real backend, dedicated databases)

Every suite runs against the real PostgreSQL/Valkey containers
(`logos-p013d-r1-postgres` :5544, `logos-p013d-r1-valkey` :6388) on its own
database. Counts are from the final run after the §3 fixes.

| Suite | Focus | Tests | Assertions | Failures |
|-------|-------|-------|-----------|----------|
| P0-018B1 component/token merge | `rpc-logos-component-merge-test` | 47 | 277 | 0 |
| P0-018A native library merge | `rpc-logos-native-library-merge-test` | 11 | 74 | 0 |
| Real HTTP main-merge | `rpc-logos-main-merge-http-test` | 6 | 79 | 0 |
| QA2 Gemini conflict | `rpc-logos-qa2-conflict-test` | 3 | 34 | 0 |
| QA1 Gemini regression | `rpc-logos-qa1-regression-test` | 12 | 83 | 0 |

Total: **79 tests, 547 assertions, 0 failures.**

Representative acceptance cases now proven end to end:

- C-05: source rename + target path both preserved after merge (real sibling
  merge, full resulting component and root shape asserted, not just status).
- C-06: same-field divergent edit classifies `conflict`, merge refused.
- Competing sibling edits: `conflict`, merge refused (QA2).
- Source edit vs target soft-delete: `conflict`, merge refused (QA2).
- Protected-Main direct writes denied; approval of an unsupported/conflict
  preview rejected with `review-preview-unsupported`.
- Rejected merges leave Main revn, data, snapshots and the ledger unchanged
  (negative controls retained).
- Accepted merges assert the complete resulting state (component record,
  subtree edges, root naming, colours, typographies, tokens).
- Replay/atomicity negative controls (post-persist failure rolls back) retain
  green.

## 6. Contract reconciliation (P0-018B0)

The corrections move behaviour **toward** the P0-018B0 contract. Only one row
still differs and is proposed as an amendment; P0-018B0 was **not** edited
unilaterally.

| Row | B0 expected | Result after CF1-R1 | Classification |
|-----|-------------|---------------------|----------------|
| C-05 | `compatible`, both edits kept | both edits **now kept**; reported `source-only` (appliable) | Safe detail: the kind label differs, the required outcome (both edits kept) now holds. The preview has no separate "compatible" apply path today; `source-only` means "apply this source entry", and the op is field-scoped so the target edit is preserved. **Proposed amendment:** label C-05 `compatible` if a distinct kind is wanted; no data-integrity change. |
| C-06 | `conflict` | `conflict` | Restored to contract. |
| C-14 | `unsupported` | `source-only` soft delete (unchanged from B1) | Existing B1 adjustment, untouched by this pass. |
| T-13 | `unsupported` | `source-only` set rename (unchanged from B1) | Existing B1 adjustment, untouched by this pass. |
| D4 (new) | not enumerated | added tokens/themes with dangling refs → `unsupported` with a precise reason | **Stronger** than B0 (B0 only covered existing-asset rename/delete). No conflict; complements D1–D3. |

The only open item for the CTO is whether to formalise C-05 as `compatible` in
the preview vocabulary. Functionally the merge meets the B0 requirement (both
independent edits are kept); only the kind label differs. No data is lost and
no unsafe change applies.

## 7. Safety posture

- **No push, no merge to main, no deploy, no live migration, no activation.**
  All commits are local; the operator pushes from their own shell.
- No remote was modified. No other worktree or the primary checkout was
  touched.
- `CHANGES.md` was not edited.
- Test safety was preserved, not weakened: every QA negative control, the
  protected-Main refusal, the approval rejection, the rollback atomicity check
  and the QA reset guard are green and unchanged.

## 8. Commands (reproducible)

Postgres + Valkey containers as above. From `backend/`:

```sh
export JAVA_HOME=/usr/lib/jvm/java-27-openjdk
export PATH=$JAVA_HOME/bin:$PATH
export JAVA_CMD=$JAVA_HOME/bin/java
export PENPOT_TEST_DATABASE_USERNAME=penpot PENPOT_TEST_DATABASE_PASSWORD=penpot
export PENPOT_TEST_REDIS_URI="redis://127.0.0.1:6388/9"

# P0-018B1
PENPOT_TEST_DATABASE_URI="postgresql://127.0.0.1:5544/penpot_p018b1" \
  clojure -Sthreads 1 -M:dev:test --focus backend-tests.rpc-logos-component-merge-test

# P0-018A
PENPOT_TEST_DATABASE_URI="postgresql://127.0.0.1:5544/penpot_p018b1" \
  clojure -Sthreads 1 -M:dev:test --focus backend-tests.rpc-logos-native-library-merge-test

# Real HTTP (port 34531)
PENPOT_TEST_DATABASE_URI="postgresql://127.0.0.1:5544/penpot_p018b1_http" \
  PENPOT_P013C_HTTP_DATABASE_URI="postgresql://127.0.0.1:5544/penpot_p018b1_http" \
  PENPOT_HTTP_PORT=34531 \
  clojure -Sthreads 1 -M:dev:test --focus backend-tests.rpc-logos-main-merge-http-test

# QA2 / QA1 (destructive reset allowed on dedicated QA DBs only)
PENPOT_TEST_DATABASE_URI="postgresql://127.0.0.1:5544/penpot_p018b1_qa2" \
  PENPOT_QA_ALLOW_DESTRUCTIVE_RESET=true \
  clojure -Sthreads 1 -M:dev:test --focus backend-tests.rpc-logos-qa2-conflict-test
PENPOT_TEST_DATABASE_URI="postgresql://127.0.0.1:5544/penpot_p018b1_qa1" \
  PENPOT_QA_ALLOW_DESTRUCTIVE_RESET=true \
  clojure -Sthreads 1 -M:dev:test --focus backend-tests.rpc-logos-qa1-regression-test
```

Formatting: `cljfmt 0.15.5` check clean on all touched files.

## 9. Acceptance recommendation

The demonstrated data-loss (C-05) and misclassification (C-06) defects are
fixed, and both Gemini QA defects are fixed on the corrected engine. All five
suites are green with safety controls intact. Recommendation: **accept
P0-018B1-CF1-R1 as COMPLETE**, pending CTO decision on the single open
vocabulary question in §6 (whether C-05 should be labelled `compatible`).
