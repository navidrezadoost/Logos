# P0-018B0 — Component & Token Merge Contract

- **Status:** Contract ready for implementation.
- **Owner:** Deepseek.
- **Base:** `logos/p0-018a-native-library-approved-merge` @ `90a5a44ba9`.
- **Branch:** `logos/p0-018b0-component-token-merge-contract`.
- **Scope:** Implementation-ready technical contract for merging Components,
  Component Variants and Design Tokens through the approved Main merge path.
- **Verdict:** **COMPLETE.** Components and Tokens can be merged part by part
  using the native change vocabulary that already exists. The current engine
  treats them as opaque and fails closed. This document defines how to lift
  that boundary without changing the merge algorithm or the atomic transaction.

> This document is a contract, not code. It makes no change to the shared
> merge engine in `backend/src/app/rpc/commands/logos_branches.clj`. It tells
> the implementation owner exactly what to build, in what order, and under
> what invariants.

---

## 1. Why this exists

P0-018A merged **colors** and **typographies** per asset through the only
authorized Main write path: `merge-approved-logos-branch-review` →
`logos/execute-merge!`. Components and the tokens library stayed **fail
closed**: any change to them is reported as `:unsupported` and blocks
approval with `:review-preview-unsupported`.

That boundary is correct but incomplete. Components and Design Tokens are the
bulk of a real library. This contract says how to merge them safely.

The design question is one thing: **are Components and Tokens flat maps of
atomic values (like a colour), or are they graphs with cross-references that
must move together?**

Native source answers that. It is the source of truth for every claim below.

---

## 2. Verified native schemas and source locations

Each entry names the exact file and construct this contract relies on. An
implementer must re-read these before coding.

### 2.1 Components

| Item | Source | Notes |
| --- | --- | --- |
| `schema:component` | `common/src/app/common/types/component.cljc` | `:id`, `:name`, `:path`, `:modified-at`, `:objects` (optional), `:main-instance-id`, `:main-instance-page`, `:plugin-data`, plus `schema:variant-component`. |
| Component `:objects` | `app.common.types.page/schema:objects` | `[:map-of ::sm/uuid cts/schema:shape]`, the main-instance subtree. |
| Variant fields | `app.common.types.variant` | `:variant-id` (uuid), `:variant-properties` (vector of `{:name :value}`). Base shape carries `:variant-id`, `:variant-name`, `:variant-error`. |
| Component list ops | `app.common.types.components-list` | `add-component`, `mod-component`, `update-component`, `mark-component-deleted`, `get-component`. `mod-component` touches `:modified-at` unless only `:annotation`/`:modified-at`/`:variant-id`/`:variant-properties` changed. |
| Shape cross-references | `app.common.types.shape` | `:component-id`, `:component-file`, `:component-root`, `:main-instance`, `:shape-ref`, `:remote-synced`, `:touched`, `:applied-tokens`, `:variant-id`. |
| Predicates | `common/src/app/common/types/component.cljc` | `instance-head?`, `main-instance?`, `is-main-of?`, `main-instance-of?`, `diff-components`, `resolve-sync-group`, `detach-shape`, `rehead-shape`, `unhead-shape`. |

### 2.2 Design Tokens

| Item | Source | Notes |
| --- | --- | --- |
| `TokensLib` | `common/src/app/common/types/tokens_lib.cljc` | `deftype TokensLib [sets themes active-themes]`. `datafy` yields `{:sets :themes :active-themes}`. |
| Sets | same | Ordered map tree of `TokenSet` (`id name description modified-at tokens`) keyed by prefixed path (`G-`/`S-`). A set is a plain set of token instances by name. |
| Tokens | same | `Token` record `[id name type value description modified-at]`. Value may contain `{ref}` strings. |
| Themes | same | `TokenTheme [id name group description is-source external-id modified-at sets]` keyed by group then name. `:sets` is a set of *set names*. A hidden theme (`uuid/zero`) is always present. |
| Active themes | same | `:active-themes` is a set of theme *paths*. |
| Token schema | `app.common.types.token/schema:token-attrs` | `:id :name :type :value :description :modified-at`. `:type` is from `token-types`. |
| References in values | `app.common.types.token` | `find-token-value-references`, `references-token?`, `update-token-value-references`, `schema:token-ref`. A reference is a token name in `{}`, e.g. `{color.primary.base}`. |
| `TokensStatus` | `app.common.types.tokens-status` | `[active-theme-ids active-set-ids]`, both sets of uuids. |
| Granular change ops | `common/src/app/common/files/changes.cljc` | See §2.3. |

### 2.3 The native change vocabulary (the decisive finding)

The change log already has **part-level** token and component operations. This
is what makes part-by-part merge possible without inventing a merge algorithm.

Component ops (with `process-change` handlers in `changes.cljc`):

- `:add-component` — `{id name path main-instance-id main-instance-page [variant-id variant-properties]}`
- `:mod-component` — `{id [name] [path] [variant-id] [variant-properties]}`; does **not** carry `:objects`
- `:del-component` — `{id [delta skip-undelete?]}`
- `:restore-component` — `{id page-id}`
- `:purge-component` — `{id}`

Token ops:

- `:set-tokens-lib` — replaces the **whole** library (opaque; used by imports)
- `:set-token` — `{set-id token-id attrs}`; `attrs nil` deletes the token
- `:set-token-set` — `{id attrs}`; `attrs nil` deletes the set
- `:set-token-theme` — `{id attrs}`; `attrs nil` deletes the theme
- `:set-tokens-status` — `{theme-ids set-ids}`
- `:set-own-tokens-status` — same shape
- `:rename-token-set-group`, `:move-token-set`, `:move-token-set-group` — structural set ops
- `:set-tokens-source` — library linkage

Two consequences follow and drive the whole contract:

1. **Tokens are not one atomic value.** The part-level ops let a merge apply a
   single token, set or theme change to the target without rewriting the rest
   of the library. `:set-tokens-lib` remains the only whole-library op and
   stays fail closed.
2. **Components are more than a flat map.** A component owns a subtree
   (`:objects`) whose shapes live in the **pages**, not in the component. The
   component only names its root (`:main-instance-id`, `:main-instance-page`).
   A component merge must therefore move the component record **and** its
   subtree **and** the references **together**.

---

## 3. Component reference model (why the current engine treats it as opaque)

The engine marks these as `opaque-library-keys`: `:components`,
`:tokens-lib`, `:tokens-source`, `:tokens-status`, `:own-tokens-status`. It
reports any change to them as `:unsupported`.

For components, the reason is structural. A component is **not** a
self-contained value:

```
file-data
├─ :components {component-id → component}
│                ├─ :main-instance-id ──┐
│                ├─ :main-instance-page ┤ points into pages-index
│                └─ :objects  (the main-instance subtree, may be absent)
│
└─ :pages-index {page-id → page}
                 └─ :objects {shape-id → shape}
                               ├─ :component-id ───→ component-id
                               ├─ :component-file ─→ library file id
                               ├─ :main-instance  (this shape is a component root)
                               ├─ :shape-ref ─────→ another shape-id (sync)
                               ├─ :variant-id ────→ component :variant-id
                               └─ :applied-tokens ─→ token names
```

Invariants that must hold after any merge:

- **C1.** `(get-in component [:objects :main-instance-id])` is the component
  root, if it has one. When `:objects` is present it must contain the root.
- **C2.** The shape at `[page :objects :main-instance-id]` (on
  `:main-instance-page`) exists and carries `:main-instance true` and
  `:component-id = component-id`.
- **C3.** Every instance shape with `:component-id = c` references a component
  that exists in `:components` (or in a library this file uses). Deleting a
  component while instances remain is only legal through
  `mark-component-deleted` (soft delete), never a hard drop.
- **C4.** Variant components share one `:variant-id`. If any member survives,
  the set must stay internally consistent (`:variant-properties` unique per
  member).
- **C5.** `:shape-ref` inside a subtree points at a shape that is reachable
  through the same component's sync tree.

Because of C1–C5, a merge that touches a component must apply more than one
native op in one transaction. That is possible with `:add-obj`, `:mod-obj`,
`:del-obj`, `:add-component`, `:mod-component`, `:del-component`,
`:restore-component` — all already exist and all go through
`cpc/process-changes`, exactly as `apply-merge-ops` already does today.

**Variant handling.** A *variant component* is a normal component with
`:variant-id` and `:variant-properties`. There is no separate container
object in file data. Merging variants is merging their components and the
`:variant-id` / `:variant-properties` fields. No new mechanism is required.

---

## 4. Token dependency model (why tokens can be split)

A tokens library is a tree plus two reference relations:

```
TokensLib
├─ :sets    {prefixed-path → TokenSet | {…groups…}}
│              token-set {name → Token}   Token.value may contain {ref}
├─ :themes  {group → {name → TokenTheme}}  TokenTheme.sets = #{set-names}
└─ :active-themes  #{theme-paths}
```

Dependencies that form a graph:

- **D1 (value references).** A token value may contain `{name}` pointing at
  another token by name. Renaming or deleting a token can break a reference in
  another token's value.
- **D2 (theme→set membership).** A theme names its enabled sets by set name.
  Deleting or renaming a set must update every theme's `:sets`.
- **D3 (status references).** `:tokens-status` and `:own-tokens-status` carry
  active theme ids and set ids. Deleting a theme or set leaves a dangling id
  in status.
- **D4 (token→set containment).** A token lives in exactly one set. Token id
  is unique in the library; the library enforces its own invariants in
  `make-tokens-lib` / `check-tokens-lib-map`.

The `:set-token`, `:set-token-set`, `:set-token-theme`,
`:set-tokens-status` ops apply these as part-level edits. `process-changes`
keeps the structure valid because the ops go through `TokensLib`'s protocol
methods (`add-token`, `update-token`, `delete-token`, `add-set`,
`update-set`, `delete-set`, `update-theme`, `delete-theme`).

**Consequence:** a token merge is a set of part-level ops, each referencing a
stable id (`set-id`, `token-id`, `theme-id`). The merge does **not** need to
reconstruct the whole library. Only `:set-tokens-lib` and the structural set
ops that cannot be expressed by id (`:rename-token-set-group`,
`:move-token-set`, `:move-token-set-group`) remain hard for a part-level
merge, and those stay fail closed in the first slices.

---

## 5. Component and Token identity for merge

The engine classifies a preview against a merge base with `classify-key`. For
assets it uses `compare-library-asset`. This contract reuses that shape for
both domains, with **identity-first** comparison.

### 5.1 Component identity

- Primary key: `:id` (uuid).
- A component change is classified per id: `added`, `modified`, `deleted`.
- `:modified-at` is *bookkeeping*, not content. `mod-component` bumps it
  whenever a meaningful field changes. The preview must treat
  `:modified-at` as an **ignored** key (`diff-components` already excludes
  it from the "touched" decision, and this contract excludes it from
  conflict decisions).
- The component's `:objects` subtree is compared by **shape id** under the
  existing `compare-object` logic, not as one opaque blob. That is the same
  three-way object merge the engine already performs for page shapes.
- Variant fields `:variant-id`, `:variant-properties` are content and compare
  by value.

### 5.2 Token identity

- Token: `(set-id, token-id)`. `token-id` is a uuid; names can change without
  changing identity (`Token.reid` vs `Token.rename`).
- Set: `set-id` (uuid). The set *name* (path) is content, not identity.
- Theme: `theme-id` (uuid). The hidden theme (`uuid/zero`) is structural and
  is never merged as content.
- Status: one value (`:tokens-status`, `:own-tokens-status`) compared whole.
- `:tokens-source` (library linkage) is one value and stays **fail closed** in
  this contract; it is not part of an asset merge.

### 5.3 What "mergeable" means here

A component or token entry is a **candidate** for merge when its source-only
change can be applied to the target with the native ops in §2.3 **and** passes
the invariants of §3 and §4 after application. If it cannot, it is
`:unsupported`, never `:conflict`, never "source wins".

This preserves the P0-018A rule: **a change the engine cannot apply with its
invariants intact fails closed, and approval rejects it.**

---

## 6. Three-way merge semantics

The engine already computes three-way classification:

```
classify-key b s t
  source-changed? = (not= s b)
  target-changed? = (not= t b)
  none | source-only | target-only | identical | conflict
```

This contract applies that classification to every node of the two domains.

### 6.1 Classification (unchanged)

| base vs source vs target | kind | applied? |
| --- | --- | --- |
| s = b, t = b | none | no-op |
| s ≠ b, t = b | source-only | apply source |
| s = b, t ≠ b | target-only | no-op (keep target) |
| s ≠ b, t ≠ b, s = t | identical | no-op (already same) |
| s ≠ b, t ≠ b, s ≠ t | conflict | **reject the whole review** |

The engine already rejects `:conflict` and `:unsupported` in
`check-preview-approvable!` and in `merge-logos-branch-tx`. This contract does
**not** add resolution UI. Conflicts are surfaced, not auto-resolved. That is
deliberate and true to the existing system.

### 6.2 Component merge semantics (what `:components` merge becomes)

For each component id present in any of base/source/target:

- **added** (b nil, s present, t nil) → apply `:add-config` group:
  - `:add-obj` for every shape in `component.objects` (ancestors first), then
  - `:add-component` with `{id name path main-instance-id main-instance-page [variant-*]}`.
- **deleted** (b present, s nil, t = b) → `:del-component` (soft delete).
- **modified on a field** (name/path/variant-*) → `:mod-component`.
- **modified on its `:objects` subtree** → reused object merge:
  `:mod-obj` / `:add-obj` / `:del-obj` per shape id inside the subtree, then
  one `:mod-component` to refresh `:objects` (or as required by `mod-component`
  when `:objects` is set).
- **deleted on target, edited on source** → conflict (`edit-delete`).
- **instances of the component exist on the target that the source does not
  update** → fine, `:mod-component`/`:mod-obj` keep them in sync through the
  native sync logic; but a **hard** change of `:main-instance-id` that leaves
  orphan instances → `:unsupported` (C3/C4 would break).

The preview entry shape reuses the asset entry plus a nested shape list:

```clojure
{:scope "component"
 :asset-id component-id
 :kind "source-only" | "compatible" | "conflict" | "unsupported" | ...
 :op "added" | "modified" | "deleted"
 :changed-keys [...]            ; component-level fields
 :object-changes [...]          ; per-shape entries, sorted by id
 :invariants [:C1 :C2 :C3 ...]  ; invariants the planned ops must satisfy
 }
```

### 6.3 Token merge semantics (what `:tokens-lib` merge becomes)

Decompose the library by identity and use part-level ops:

For each **set** by `set-id`:

- added → `:set-token-set {:id set-id :attrs <set>}`
- deleted → `:set-token-set {:id set-id :attrs nil}`
- renamed (same id, new name) → `:set-token-set {:id set-id :attrs <set>}`
  (the set carries its new name; the protocol keeps tokens intact)

For each **token** by `(set-id, token-id)`:

- added → `:set-token {:set-id .. :token-id .. :attrs <token>}`
- deleted → `:set-token {.. :attrs nil}`
- modified → `:set-token {.. :attrs <token>}`

For each **theme** by `theme-id` (excluding hidden):

- added / modified / deleted → `:set-token-theme {:id .. :attrs <theme>|nil}`
- a theme's `:sets` change applies through the same op; the engine then checks
  D2 (the named sets must exist in the merged library).

For **status**:

- `:tokens-status` / `:own-tokens-status` compare whole. A change on the
  source is applied via `:set-tokens-status` / `:set-own-tokens-status`;
  then the engine checks D3 (ids still resolve).

For **structural set ops** (`:rename-token-set-group`, `:move-token-set`,
`:move-token-set-group`) and **`:set-tokens-lib`** and **`:set-tokens-source`**:

- Any source change here is `:unsupported` in slices B0-A…B0-D. They can be
  added later as dedicated slices once the identity-based merge is proven.

### 6.4 Empty/structural rule

- A token whose only change is `:modified-at` is `none` (bookkeeping).
- A deleted token whose id is still referenced by a source token value is
  still a valid delete; the reference simply resolves to nothing at the
  target only if both sides agree. If the source deletes X and also
  rewrites the reference in Y to remove `{X}`, both are applied together.
  If the source deletes X but a **target** token still references `{X}`
  and the source did not touch it, that is `:unsupported` (D1 would break).

---

## 7. Conflict matrix

The full enumerated matrix lives in the companion document
`P0-018B0-FIXTURES-AND-CONFLICT-MATRIX.md`. Summary:

| Domain | Scenario | Kind | Approvable |
| --- | --- | --- | --- |
| Component | add on source, absent on target | source-only | yes |
| Component | edit on source, unchanged target | source-only | yes |
| Component | delete on source, unchanged target | source-only | yes |
| Component | edit source vs edit target (different fields) | compatible | yes |
| Component | edit same field both sides, different values | conflict | no |
| Component | delete source vs edit target | conflict | no |
| Component | rename main-instance break would orphan instances | unsupported | no |
| Component | add subtree with dangling `:shape-ref` | unsupported | no |
| Component | variant set partially merged (one member conflicts) | conflict | no |
| Token | add token/set/theme | source-only | yes |
| Token | edit token value/description/type | source-only | yes |
| Token | delete token not referenced anywhere | source-only | yes |
| Token | rename token keeping references valid | source-only | yes |
| Token | delete token still referenced by untouched target token | unsupported (D1) | no |
| Token | edit same token both sides differently | conflict | no |
| Token | add theme naming a set only source has | source-only | yes |
| Token | theme references a set target deleted | unsupported (D2) | no |
| Token | status references deleted theme | unsupported (D3) | no |
| Token | `:set-tokens-lib` whole rewrite | unsupported | no |
| Token | structural set move/rename | unsupported (B0-A…D) | no |

---

## 8. Atomicity, transaction and validation requirements

The engine already guarantees this for colours; the contract requires the
same for components and tokens.

- **A1 — One transaction.** All component and token ops for a review are
  produced by `merge-ops` and applied by `apply-merge-ops` in one
  `cpc/process-changes` call, inside the same `db/tx-run!` that writes the
  ledger row and target revision. There is no partial merge.
- **A2 — Recompute before apply.** `merge-logos-branch-tx` recomputes the
  preview under lock and rejects a stale `source-revn`/`target-revn`/
  `base-revn`/`digest`. Component and token ops share that check.
- **A3 — Validate the merged file.** Before persist, the engine runs
  `val/validate-file-schema!` and `val/validate-file-affected!` on the merged
  snapshot. The contract requires new **affected-id** coverage for component
  and token ops so a broken C1–C5 or D1–D4 is rejected before persist
  (§11).
- **A4 — Fail closed on conflict/unsupported.** Approval rejects any preview
  with a `:conflict` or `:unsupported` summary kind
  (`check-preview-approvable!`). This applies unchanged.
- **A5 — No partial record on failure.** On any exception the transaction
  rolls back: no ledger row, no target revision bump, no checkpoint. The
  existing `failed-library-merge-leaves-main-unchanged` test proves this and
  must stay green.

---

## 9. Security invariants

- **S1 — Same single write path.** Components and tokens merge only through
  `merge-approved-logos-branch-review` → approved review → capability. Direct
  `update-file` to Main stays blocked by `main-prot/assert-writable!`.
- **S2 — Same authorization.** Read on source, edit on target, project grant
  for Organization Projects. A denial is `not-found` (no probe).
- **S3 — No client-supplied ops.** The server computes ops from the preview;
  the client supplies only branch ids and the digest. Component/token ops are
  never accepted from the client.
- **S4 — Opaque data stays opaque.** `:set-tokens-lib`, `:tokens-source`, and
  structural set ops remain `:unsupported` until their own slices land. The
  contract forbids merging them by side-effects or "winner" rules.
- **S5 — No silent field drops.** A component or token field the merge does
  not understand is compared, and if changed is `:unsupported`, never dropped.
- **S6 — Feature gate.** `assert-feature-enabled` (`:logos-branches`) stays
  the first check on every command.

---

## 10. Implementation slices

Each slice is independently mergeable behind the existing fail-closed
boundary. Until a slice is complete, its domain is still `:unsupported`.
Slices only **narrow** the unsupported set; they never weaken an invariant.

### P0-018B1-A — Component identity classification (read-only, no apply)

- Extend `compute-preview` to classify `:components` per id using `:id`,
  ignoring `:modified-at`, comparing `:objects` by shape id with
  `compare-object`.
- Emit `scope: "component"` entries with `changed-keys` and nested
  `object-changes`.
- **Still fail closed**: any non-`none` component entry keeps the summary kind
  `:unsupported`, so approval still rejects. This slice only makes the
  preview richer and testable.
- Tests: component added / edited / deleted previews; `:modified-at` ignored.

### P0-018B1-B — Component apply (single component add/edit/delete, no variant edge cases)

- `component-merge-ops` in `merge-ops`: translate `source-only` component
  entries into `:add-obj` (ancestors first) + `:add-component` /
  `:mod-component` / `:del-component`.
- Moving the subtree through `:add-obj`/`:mod-obj`/`:del-obj` reuses the
  existing object pipeline.
- Invariants C1–C3 checked before persist via new affected-id coverage (§11).
- Tests: add/edit/delete a component into a branch and merge into a sibling.
- Conflicts and variant edge cases stay `:unsupported`/`:conflict`.

### P0-018B1-C — Component variants

- Classify `:variant-id`/`:variant-properties` as content.
- Enforce C4: a variant set is merged as a unit; if any member conflicts, the
  whole set is `:conflict`.
- Tests: add two variant members, edit properties, conflicting member.

### P0-018B1-D — Token identity classification (read-only, no apply)

- Decompose `:tokens-lib` by set/token/theme/status identity in the preview.
- Emit `scope: "token"` / `"token-set"` / `"token-theme"` / `"tokens-status"`.
- **Still fail closed** at approval; this slice only makes them testable.

### P0-018B1-E — Token apply (part-level ops)

- `token-merge-ops` in `merge-ops`: `:set-token`, `:set-token-set`,
  `:set-token-theme`, `:set-tokens-status`, `:set-own-tokens-status`.
- D1–D3 checked before persist. `:set-tokens-lib`,
  `:tokens-source`, and structural set ops remain `:unsupported`.
- Tests: add/edit/delete token; add/edit/delete set; add/edit/delete theme;
  status change; reference/status dangling → unsupported.

### P0-018B1-F — Hardening and handover

- Full conflict matrix from the companion doc as executable tests.
- FI-S1 atomicity test for components and tokens (mirror
  `failed-library-merge-leaves-main-unchanged`).
- HTTP test through the real Undertow path for one component and one token.
- Handover note for the next owner.

---

## 11. Required affected-id coverage (validation)

`files/validate.cljc` `extract-affected-ids` currently maps component changes
to component-ids and gives library/token ops no affected ids. The contract
requires:

- `:add-component` / `:mod-component` / `:del-component` → affected
  component ids **and** the page ids that hold their instances and root shapes.
- `:set-token` / `:set-token-set` / `:set-token-theme` /
  `:set-tokens-status` / `:set-own-tokens-status` → affected token/set/theme
  ids **and** the library file id.
- New invariant checks C1–C5 / D1–D4 run in `validate-file-affected!` for the
  merged snapshot.

Until this coverage exists, a component/token merge must not be enabled: a
broken reference would pass validation silently. This is the hard dependency
between slices B and E and slice F's validation work.

---

## 12. Unsupported cases (and why)

These stay fail closed in P0-018B0. Each has a reason that survives an
implementation review.

1. **Whole library rewrite `:set-tokens-lib`.** It has no per-asset identity;
   merging two rewrites has no principled winner. Recorded as `:unsupported`.
2. **Structural set ops** (`:rename-token-set-group`, `:move-token-set`,
   `:move-token-set-group`). Sets are keyed by path; a move rewrites many
   names at once and can collide. Deferred until identity-based merge is
   proven.
3. **`:tokens-source` / library linkage.** Changing the library a file draws
   tokens from is a file-level decision, not an asset merge.
4. **Renaming `:main-instance-id` to a shape that does not exist on the
   target.** Would orphan instances (C2/C3).
5. **Component subtree with dangling `:shape-ref`.** C5 would break.
6. **Deleting a token still referenced by an untouched token value.** D1
   would break.

A case moves out of this list only through a named slice with its own tests.

---

## 13. Exit strategy / next owner

- **Verdict:** COMPLETE. The contract is implementation-ready: schemas
  verified with sources, reference models defined, three-way semantics
  mapped to native ops, conflict matrix enumerated, atomicity and security
  invariants stated, slices ordered, unsupported cases reasoned.
- **Next owner:** P0-018B1 implementer. Start at slice **A** (read-only
  classification), then **B**, then **C**; in parallel **D**, then **E**; the
  validation work in §11 must land before **E** is enabled; **F** hardens.
- **Hard rule carried forward:** no push, no live migration, no production
  activation. The fail-closed boundary stays in place until each slice's
  tests are green.

The companion fixture catalog is
`docs/reports/p0-018/P0-018B0-FIXTURES-AND-CONFLICT-MATRIX.md`.
