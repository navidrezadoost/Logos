# P0-018B0 — Fixtures and Conflict Matrix

Companion to `P0-018B0-COMPONENT-TOKEN-MERGE-CONTRACT.md`.

This document enumerates every component and token merge scenario the
implementation must cover, states its expected classification, and marks
which scenarios are executable today (fail closed) versus which are pending
specs for a named slice.

**Grounding.** "Executable today" scenarios reuse the harness in
`backend/test/backend_tests/rpc_logos_native_library_merge_test.clj`
(P0-018A). They run against isolated PostgreSQL and exercise the real
approved Main merge path. "Pending spec" scenarios are **documented** and must
**not** be reported as passing until their slice lands. A pending spec is a
contract for a future test, not a test.

No new test framework is introduced. Every fixture below is expressible with
the existing `fixture` / `create-branch!` / `update-file!` / `preview!` /
`approved-review!` / `execute-merge!` helpers.

---

## 1. Fixture building blocks

Names refer to helpers already in the P0-018A test namespace.

| Block | Helper / op | Notes |
| --- | --- | --- |
| Main fixture | `(fixture prepare)` | Organization Project, protected Main, one branch. `prepare` seeds Main before lineage. |
| Sibling branch | `(create-branch! owner file-id "sibling")` | Needed for two-sided conflicts, since Main is immutable outside merges. |
| Edit a branch file | `update-file!` | Sends native `change` maps. |
| Add a component | `:add-obj` then `:add-component` | Mirrors `component-change-fails-closed`. |
| Add a token set | `:set-tokens-lib` on a branch (today), `:set-token-set` after B0-E | Today the only op is the whole-library set, which fails closed. |
| Preview | `(preview! owner src tgt)` | Read-only three-way. |
| Approve | `approved-review!` / `approve!` | Rejects conflict/unsupported. |
| Merge | `execute-merge!` | Applies ops, one transaction. |

The shape map used to build a component root is the one already in
`component-change-fails-closed` (`:rect` with `selrect`, `:points`,
`:transform`, `:frame-id`, `:parent-id`).

---

## 2. Conflict matrix

Legend for "Status":

- **EXEC (fail closed)** — runnable today; asserts the change is
  `:unsupported` or `:conflict` and approval rejects. This is the current
  real behaviour.
- **PENDING (slice X)** — the merge success or the exact classification is a
  future contract. Must not be marked passing.

### 2.1 Components

| # | Scenario | Expected kind | Approvable | Ops (once implemented) | Status |
| --- | --- | --- | --- | --- | --- |
| C-01 | Add a component on source (root + subtree) | source-only | yes | `:add-obj*` + `:add-component` | PENDING (B) |
| C-02 | Edit a component field (name) on source | source-only | yes | `:mod-component` | PENDING (B) |
| C-03 | Edit a shape inside component `:objects` on source | source-only | yes | `:mod-obj` + `:mod-component` | PENDING (B) |
| C-04 | Delete a component on source (instances none on target) | source-only | yes | `:del-component` | PENDING (B) |
| C-05 | Edit source field A vs edit target field B | compatible | yes | `:mod-component` (source keys only) | PENDING (B) |
| C-06 | Edit same field both sides, different values | conflict | no | — | PENDING (B) |
| C-07 | Delete source vs edit target | conflict | no | — | PENDING (B) |
| C-08 | Add subtree with dangling `:shape-ref` | unsupported | no | — | PENDING (B) |
| C-09 | Rename `:main-instance-id` to missing shape | unsupported | no | — | PENDING (B) |
| C-10 | Any component change (current) | unsupported | no | — | **EXEC** |
| C-11 | Add two variants with same `:variant-id` | source-only | yes | `:add-component` x2 | PENDING (C) |
| C-12 | Edit `:variant-properties` on source | source-only | yes | `:mod-component` | PENDING (C) |
| C-13 | One variant member conflicts, siblings fine | conflict (whole set) | no | — | PENDING (C) |
| C-14 | Delete one variant member but instances remain | unsupported | no | — | PENDING (C) |

Current executable assertion for C-10 is `component-change-fails-closed`:
preview summary `:unsupported` positive, change `{scope "file" key
:components}`, approval error `:review-preview-unsupported`, Main revn
unchanged.

### 2.2 Design Tokens

| # | Scenario | Expected kind | Approvable | Ops (once implemented) | Status |
| --- | --- | --- | --- | --- | --- |
| T-01 | Add a token set with tokens | source-only | yes | `:set-token-set` (+ `:set-token` for tokens) | PENDING (E) |
| T-02 | Add a token to an existing set | source-only | yes | `:set-token` | PENDING (E) |
| T-03 | Edit a token value/description/type | source-only | yes | `:set-token` | PENDING (E) |
| T-04 | Delete a token, no references | source-only | yes | `:set-token {:attrs nil}` | PENDING (E) |
| T-05 | Rename a token, references updated together | source-only | yes | `:set-token` names + refs | PENDING (E) |
| T-06 | Delete a token referenced by an untouched target token | unsupported (D1) | no | — | PENDING (E) |
| T-07 | Edit the same token both sides differently | conflict | no | — | PENDING (E) |
| T-08 | Add a theme naming a source-only set | source-only | yes | `:set-token-set` then `:set-token-theme` | PENDING (E) |
| T-09 | Theme references a set target deleted | unsupported (D2) | no | — | PENDING (E) |
| T-10 | Status references a deleted theme/set | unsupported (D3) | no | — | PENDING (E) |
| T-11 | Change `:tokens-status` on source | source-only | yes | `:set-tokens-status` | PENDING (E) |
| T-12 | Whole library rewrite `:set-tokens-lib` | unsupported | no | — | **EXEC** |
| T-13 | Structural set move/rename | unsupported | no | — | PENDING (D) read / PENDING (E+) apply |
| T-14 | `:tokens-source` change | unsupported | no | — | stays unsupported |
| T-15 | Any token change (current) | unsupported | no | — | **EXEC** |

Current executable assertion for T-12/T-15 is
`tokens-library-change-fails-closed`: preview summary `:unsupported` positive,
change `{scope "file" key :tokens-lib}`, approval error
`:review-preview-unsupported`, Main revn unchanged.

---

## 3. Cross-cutting invariants (must hold after apply)

These are the post-apply checks the merge must guarantee. Each has a fixture
that must fail closed if the invariant would break.

| Invariant | Fixture | Domain | Status |
| --- | --- | --- | --- |
| C1 root in `:objects` | add component, verify root present | Component | PENDING (B) |
| C2 instance/root on page | add component, verify `:main-instance` shape on page | Component | PENDING (B) |
| C3 no orphan instances | delete component with live instances → unsupported | Component | PENDING (B) |
| C4 variant set consistent | one member conflicts → whole set conflict | Component | PENDING (C) |
| C5 `:shape-ref` reachable | dangling `:shape-ref` → unsupported | Component | PENDING (B) |
| D1 value references resolve | delete referenced token → unsupported | Token | PENDING (E) |
| D2 theme→set membership | theme names deleted set → unsupported | Token | PENDING (E) |
| D3 status references resolve | status names deleted theme → unsupported | Token | PENDING (E) |
| D4 token in one set | token id unique in library | Token | PENDING (E) |

---

## 4. Atomicity and negative controls (executable today, must stay green)

| Fixture | Assertion | Status |
| --- | --- | --- |
| `failed-library-merge-leaves-main-unchanged` | Injected post-persist failure rolls back; Main revn, colours, ledger and review status unchanged | **EXEC** |
| `suite-detects-a-missing-library-merge` | Stripping library ops means the colour never reaches Main (proves assertions are not vacuous) | **EXEC** |
| A5 for components (mirror of above) | Injected failure after component persistence leaves Main unchanged | PENDING (F) |
| A5 for tokens (mirror of above) | Injected failure after token persistence leaves Main unchanged | PENDING (F) |

---

## 5. HTTP path fixtures (pending, slice F)

One component merge and one token merge must be proven through real Undertow
transit (`rpc_logos_main_merge_http_test.clj` pattern), not only the in-process
`th/command!` path. These are pending specs for slice F. They require a
freshly migrated isolated DB matching the migration registry, exactly as the
P0-018A HTTP test.

---

## 6. How to run the executable fixtures

From the worktree `backend/` directory, against the isolated PostgreSQL:

```
export JAVA_HOME=/usr/lib/jvm/java-27-openjdk
export PATH=$JAVA_HOME/bin:$PATH
export JAVA_CMD=/usr/lib/jvm/java-27-openjdk/bin/java
export PENPOT_TEST_DATABASE_URI="postgresql://127.0.0.1:5544/penpot_test"
export PENPOT_TEST_DATABASE_USERNAME=penpot
export PENPOT_TEST_DATABASE_PASSWORD=penpot
export PENPOT_TEST_REDIS_URI="redis://127.0.0.1:6388/9"
clojure -Sthreads 1 -M:dev:test \
  --focus backend-tests.rpc-logos-native-library-merge-test \
  > /tmp/p0-018b0-native.txt 2>&1
```

Exit code 0 means every executable fixture (including the two fail-closed
component/token tests and the atomicity tests) passed. Output is redirected to
a file first, per project rules; never pipe to a filter.

---

## 7. Summary

- **Executable today (must stay green):** C-10, T-12/T-15, plus the two
  atomicity/negative-control fixtures. These prove the boundary is real and
  the suite is not vacuous.
- **Contract-only (pending, per slice):** everything else. Each row names the
  slice that turns it into a passing test. A row is **not** "done" until its
  slice lands and its test is green.
- The matrix is the acceptance checklist for P0-018B1-A through -F.
