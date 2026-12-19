# Approved Product Decisions to Implementation Matrix

**Issue:** [#149](https://github.com/navidrezadoost/Logos/issues/149)
**Baseline inspected:** `6d056c97e3c39a9e4f9f1baa6f38f8781b642c8b`
**Branch:** `development`
**Inspection mode:** source and test inventory; no tests executed
**Product source of truth:** [`LOGOS_PRODUCT_DECISIONS_APPROVED.md`](../../LOGOS_PRODUCT_DECISIONS_APPROVED.md)

## Status rules

- **IMPLEMENTED** — source behavior matches the contract and existing tests
  cover the material path. This is not a claim that tests were run in this
  task.
- **PARTIAL** — a related foundation exists, but one or more approved
  behaviors, integrations, policy paths, or coverage requirements are absent.
- **MISSING** — no implementation for the approved behavior was found in the
  inspected source.
- **NOT VERIFIED** — source/test evidence was insufficient to make a safe
  claim. This status is distinct from a runtime test result.

All test references below mean test files or cases were found in the checkout.
They were not executed for this report. No row claims runtime verification.
Issue references use the verified GitHub issue-title mapping supplied for this reconciliation. The mapping is recorded in the roadmap; this source audit did not fetch issue bodies or execute tests.

## Verified issue workstreams

| Issue | Workstream |
|---|---|
| #149 | Architecture traceability matrix and technical ADRs |
| #150 | Effective Project authorization and Team-derived role resolution |
| #151 | Organization Owner/Admin Project content access |
| #152 | Explicit direct Main editing |
| #153 | Configurable Review/Handoff policy and Merge eligibility |
| #154 | Review eligibility and snapshot-bound decisions |
| #155 | Assigned Developer Handoff acknowledgement |
| #156 | Developer Handoff workspace UI |
| #157 | Branch Owner, contributors, scoped delegations |
| #158 | Immutable manual SemVer snapshots |
| #159 | Branch archive and historical snapshot creation |
| #160 | Durable Project activity and object attribution |
| #161 | Unified Project Activity Board |
| #162 | Organization/Project/Team lifecycle and scope transfer |
| #163 | Native Component/Token merge qualification |
| #164 | CI, governance, and release readiness |

## Product requirements

| ID | Approved behavior | Status | Source evidence | Existing test evidence (not run) | Gap, risk, and proposed order | Related issue |
|---|---|---|---|---|---|---|
| R-ORG-01 | Create Organizations with fixed owner/admin/member roles. | PARTIAL | `backend/src/app/migrations/sql/0159-add-logos-organization-tables.sql`; `backend/src/app/rpc/commands/logos_organizations.clj`: `create-logos-organization`, `update-logos-organization-member-role`, `check-last-owner!` | `rpc_logos_organizations_test.clj`; `rpc_organization_owner_permissions_test.clj` | Org lifecycle exists; administrative content visibility differs from contract. Keep this foundation; reconcile access policy before new UI. | #162 |
| R-ORG-02 | Org Project administration, role grants, and Organization Owner/Admin full content visibility. | PARTIAL | `projects.clj`: `create-logos-organization-project`, `get-logos-organization-projects`, `get-logos-organization-project-grants`, grant RPCs; `permissions.clj`: `get-organization-project-permissions` grants only direct `project_profile_rel` role | `rpc_organization_project_permissions_test.clj`; `rpc_organization_owner_permissions_test.clj`; `rpc_organization_project_http_test.clj` | Org Owner/Admin currently do not receive the contract's full content access through this resolver. Admin visibility must be explicit and distinguish admin-read from design edit. P0 authorization work. | #151 |
| R-ORG-03 | Direct project grants take precedence; explicit Team-to-Project grants resolve deterministically; Org membership alone grants no Project access. | PARTIAL | `permissions.clj`: `get-organization-project-permissions` requires explicit direct project grant and ignores legacy Team as fallback; no Logos Team-to-Project grant table/RPC found | `rpc_organization_project_permissions_test.clj`; `rpc_organization_project_isolated_test.clj`; `rpc_logos_cf6_unified_authorization_test.clj` | No Team-derived grants means precedence and multiple-team resolution are not implemented. Existing no-fallback isolation is valuable and must remain. P0 before expanding access. | #150 |
| R-ORG-04 | Direct Main-edit permission is granted explicitly and bypasses Review/Handoff while retaining attribution. | MISSING | `backend/src/app/features/logos_main_protection.clj`: `protected-main?`, Main write checks; `backend/src/app/rpc/commands/files_update.clj`; no direct Main grant/policy resolver found | `rpc_logos_main_protection_test.clj`; `rpc_logos_main_merge_test.clj` cover protection/merge paths, not approved direct-edit grant | Main is protected through a Branch/merge model. There is no explicit direct Main capability or integrated actor/object activity surface. Add server authorization before UI. | #152 |
| R-ROLE-01 | Remove `PRODUCT_DESIGNER`; retain UX/UI Designer and UX Researcher; permit eligible UX/UI Designer or Project Owner review selection. | MISSING | Current Project grants use owner/admin/editor/viewer flags in `permissions.clj`; no approved Logos design-role registry found. `logos_branch_review.reviewer_id` supports one profile, but eligibility checks are governance grants, not UX/UI role taxonomy. | `rpc_logos_branch_reviews_test.clj`; no role registry test found | Product roles and reviewer eligibility do not match the approved role contract. Define fixed role capability map and migration/backfill behavior before UI. | #154 |
| R-BR-01 | Branch has an accountable owner distinct from contributors; owner can delegate limited Branch actions. | PARTIAL | `0161-add-logos-branch-tables.sql` has `created_by`, `source_branch_id`, status; no owner/contributor/delegation tables or RPCs found; `logos_branches.clj` create/list/switch RPCs | `rpc_logos_branches_test.clj` | Creator is not an explicit owner model; no contributor roster or scoped delegation. Do not treat native file edit access as Branch ownership. Add policy and grant model. | #157 |
| R-BR-02 | Branches can start at Main or an accessible historical immutable snapshot, including an archived source. | PARTIAL | `logos_branches.clj`: `resolve-branch-source`, `create-logos-branch`; migration 0161 stores `source_revn`, nullable `source_snapshot_id` without FK; source resolution rejects archived parent | `rpc_logos_branches_test.clj` ancestry and archived-parent cases | Branching and ancestry exist, but durable immutable product snapshots and branch-from-archived history are absent. Version identity must precede historical branch support. | #159 |
| R-REV-01 | Optional Review can be selected per Branch; Project policy can make it mandatory; Owner can create a Branch exception. | PARTIAL | `logos_branch_reviews.clj`: create/assign/request changes/resubmit/approve/cancel; 0164 review/event tables; no Project workflow policy or exception model found | `rpc_logos_branch_reviews_test.clj`; HTTP counterpart | Review lifecycle is present but is initiated manually and is not governed by Project policy. No Owner override ledger. Add policy evaluation and audit before enabling mandatory gates. | #153 |
| R-REV-02 | Reviewer may be eligible UX/UI Designer or Project Owner; review binds immutable content; changed content invalidates approval. | PARTIAL | `logos_branch_reviews.clj`: `resolve-reviewer!`, `review-blockers`, `preview-context`, `approve-review`; 0164 pins revns/digest, 0165 merge provenance | `rpc_logos_branch_reviews_test.clj`; `rpc_logos_branch_reviews_http_test.clj` | Snapshot freshness is pinned to native revisions/digest, but role eligibility is not product-role based and digest does not establish a durable immutable SemVer snapshot. | #154 |
| R-HO-01 | Handoff is optional unless policy requires it; designer selects developer by default; Owner may select/restrict developer; only assigned developer acknowledges. | PARTIAL | `logos_branch_reviews.clj`: `create-handoff`, `assign-handoff-developer`, `acknowledge-handoff`, `accept-handoff`; 0167 handoff/event tables | `rpc_logos_branch_reviews_test.clj`; `migrations_logos_handoff_lifecycle_test.clj` | Backend lifecycle exists; no Project policy, Branch-stage selection, eligible-role policy, or Handoff UI caller found. Existing Handoff is coupled to approved Review. | #155 |
| R-HO-02 | Required stages gate Merge in order Review → Handoff → Merge; Project Owner can bypass/remove stages for one Branch; Head/Admin bypass only by policy. | PARTIAL | `merge-approved-review` checks approved, fresh Review and accepted Handoff when present; no general Project policy/bypass/exception table found | `rpc_logos_branch_reviews_test.clj`; `rpc_logos_main_merge_test.clj` | Current API encodes a fixed review-first path, not selectable stages or configurable requirements. No exception auditing. Must be enforced server-side and concurrency-safe. | #153 |
| R-MG-01 | Merge authority is configurable; Branch Owner/contributor needs explicit delegation; Head follows Project policy. | PARTIAL | `logos_branches.clj`: `merge-logos-branch`, `merge-logos-branch-tx`, `lock-merge-project-row!`; `logos_branch_reviews.clj`: `merge-approved-logos-branch-review`; roles currently use Project edit/admin | `rpc_logos_branches_test.clj`; auth race/lock tests | Merge rights are not derived from owner/delegation policy; some merge paths require editor grants. Add a single policy-aware authorization decision shared by all merge RPCs. | #153 |
| R-MG-02 | Detect conflicts/stale Main; atomically apply supported merge; preserve Main on failure. | PARTIAL | `logos_branches.clj`: `compute-preview`, `preview-digest`, `execute-merge!`, `merge-ops`, `apply-merge-ops`, Project lock; 0162 durable merge ledger | `rpc_logos_main_merge_test.clj`, `rpc_logos_main_merge_http_test.clj`, `rpc_logos_component_merge_test.clj`, native-library merge tests | Strong native-page/shape and concurrency foundation exists. Component/token/library support is explicitly limited/fail-closed in P0-018B1 evidence; not full contract coverage. Continue by format coverage, never weaken fail-closed behavior. | #163 |
| R-SN-01 | Manually tag immutable SemVer snapshots; separate working revisions; unique labels and stable lineage. | MISSING | Branch stores `source_revn` and optional non-FK `source_snapshot_id`; merge ledger stores retained checkpoint `file_change`; no snapshot registry, SemVer field/constraint/RPC found | Merge tests cover durable merge checkpoints, not SemVer snapshots | Native revision/checkpoint is not a product snapshot registry. Risks include GC expiry, ambiguous labels, and false immutability claims. Design durable content identity before snapshot UI. | #158 |
| R-ACT-01 | Unified Project Activity Board includes Main and every Branch and shows real actor/action/target/time, including object identity where available. | MISSING | Commands attach Penpot audit metadata; general `audit_log` is buffered/archived and is not a Logos board; merge/review/handoff have domain ledgers; no unified query/UI or shape provenance table found | `rpc_audit_test.clj`, `loggers_audit_test.clj`, branch/review tests cover event emission/state, not a unified board | Existing audit rows are not durable product history and may be archived/GC'd. Design separate durable domain activity with ACL-filtered reads and object identity. | #160 |
| R-ARC-01 | Archive hides Branch from active list but preserves snapshots, comments, workflow and activity; historical snapshot remains branchable. | PARTIAL | 0161 status includes active/archived; `get-logos-branches` reads active state; no archive RPC was found; review/merge/handoff rows reference Branch with cascade | `rpc_logos_branches_test.clj` sets archived state directly in fixtures; merge history tests | Status representation exists, but user-facing archive action, durable product snapshots, preservation against physical Branch deletion, and branch-from-archived source are absent. Retention contract is not met end-to-end. | #159 |
| R-UI-01 | UI shows workflow stages and keeps Merge unavailable when required stage is incomplete; activity is unified. | PARTIAL | `frontend/src/app/main/ui/workspace/branches.cljs` wires Branch and Review UI; P0-024 report states no Handoff caller/UI; no Activity Board UI found | frontend Branch browser evidence described in P0-024 and P0-012E reports; not run here | Branch/Review UI exists. Handoff and activity UX, Owner policy controls, delegation display and direct Main path are missing. UI must follow backend policy output. | #156, #161 |
| R-ORG-05 | Projects are either standalone or belong to one Organization; same-Organization Teams only; direct external Project collaborator is allowed. | PARTIAL | `0160-add-logos-organization-project-scope.sql` adds nullable `project.organization_id`; `projects.clj` creates scoped projects and direct grants | `rpc_organization_project_isolated_test.clj`; `rpc_organization_project_http_test.clj` | Standalone and Org Project scope plus direct grants exist. Team home scope/Org Team assignment rules and controlled Project scope transfer are not implemented as a full domain. | #162 |
| R-ORG-06 | Revoke membership/grant across RPC, editor, preview, export, thumbnail, WS, and history. | PARTIAL | `permissions.clj` gates file content/read and Branch flags; project route adapters and export/file checks exist | `rpc_organization_project_permissions_test.clj`; Branch CF7 and export authorization suites | Strong targeted security coverage exists, but no proof in this discovery that every access surface shares one resolver; Activity history route not present. Complete route inventory and race tests first. | #150, #151 |
| R-ROLE-02 | Fixed product roles; no custom per-user permission toggles. | PARTIAL | Organization DB constraint has fixed Org role values; native Project permissions use owner/admin/editor/viewer flags; no unified Logos design-role registry found | Organization/Project role tests; no unified capability matrix test found | Existing roles are fixed within their scopes, but approved cross-scope design roles and capability contracts are absent. Implement one versioned registry and migration map. | #150 |
| R-NATIVE-01 | Use native Penpot editor, document model, and persistence as the sole source of design data. | IMPLEMENTED | `logos_branches.clj` creates Branch working files through native file-copy/persistence paths; Branch file IDs get native revision streams; no parallel editor/store found | `rpc_logos_branches_test.clj`; merge persistence tests | Current architecture preserves native files. Keep this invariant through snapshot/activity additions; this is source-level only, tests not run. | #163 |
| R-HO-03 | Handoff and reviewer notifications obey Project access and do not leak protected details. | NOT VERIFIED | Handoff/review RPCs emit audit metadata; no full notification integration for Logos workflow found | No dedicated notification authorization test found | Need inspect notification delivery and payload filtering when implementing UI; do not send content to users lacking current Project scope. | #155, #156 |
| R-ACT-02 | Activity records are append-only, survive merge/archive, identify actor/action/target/time, and use actual server-authenticated actors. | PARTIAL | General audit wrapper and domain Review/Handoff/Merge ledgers exist; audit buffer lifecycle documented in `backend/src/app/loggers/audit.clj`; no unified durable event store | `loggers_audit_test.clj`, `rpc_audit_test.clj`, domain tests | Existing domain histories are useful but fragmented; generic audit buffer is archived/GC'd. Add durable Logos store and prove event attribution/retention. | #160 |
| R-UX-01 | Branch UI shows owner, contributors, source, workflow stages, assigned participants, and merge blockers; Activity Board links to object history. | PARTIAL | `frontend/src/app/main/ui/workspace/branches.cljs` shows Branch and Review state | Branch UI source and historical browser report; not run | UI lacks Branch owner/delegation, Handoff, Project policy, exception, and unified activity information. Add after backend contracts stabilize. | #156, #161 |

## Approved acceptance scenarios

| # | Scenario summary | Status | Evidence and gap |
|---:|---|---|---|
| 1 | Org member without Project grant cannot read files, Branches, previews, exports, or Activity. | PARTIAL | `get-organization-project-permissions` requires direct Project grant; tests cover content and Branch denial/revocation. Full route matrix and future Activity Board do not exist. |
| 2 | Org Owner/Admin can access all Org Project content without separate Project grant. | MISSING | Current Logos Project resolver returns only direct Project role. Existing Nitrate owner fallback is read-only and applies native standalone team routes, not Logos organization-scoped projects. |
| 3 | Direct Project role wins over Team-derived role; deterministic fallback when direct role removed. | PARTIAL | Explicit direct grants and no legacy Team fallback are implemented. Team-to-Project grants and multi-team resolution are absent. |
| 4 | UX/UI Designer selects eligible UX/UI Designer or Project Owner reviewer. | MISSING | Review supports one reviewer ID; eligibility is based on current Project permission roles, not approved design-role registry. |
| 5 | UX Researcher is supported without inferred Merge/Main rights. | MISSING | No explicit UX Researcher capability role found. |
| 6 | Contributor cannot manage other Branches or edit Main without separate grant. | PARTIAL | File/Project authorization and Main protection exist; Branch-specific owner/contributor/delegation model is absent. |
| 7 | Required Review precedes Handoff; acknowledged Handoff precedes Merge. | PARTIAL | Review/Handoff RPCs are revision-bound and approved-review-first. No configurable mandatory policy; merge gate applies through the review merge path. |
| 8 | Only assigned developer acknowledges Handoff; designer default-selects, Owner may select/restrict. | PARTIAL | Assign/acknowledge RPCs exist; no product-role eligibility or Owner policy/selection rules. |
| 9 | Branch Owner cannot remove mandatory stage; Project Owner can record a Branch exception. | MISSING | No workflow policy or exception store/resolver found. |
| 10 | Head/Admin bypass only if Project policy grants it. | MISSING | No policy-based bypass capability or exception audit found. |
| 11 | Explicit Main editor edits without Review/Handoff; Activity records actor and target. | MISSING | Main protection blocks direct Main writes; no direct Main grant. Generic audit does not supply the required integrated activity history. |
| 12 | Changes after approval make approval stale. | IMPLEMENTED | Review pins source/target/base revisions and preview digest; `review-blockers` derives staleness. Review tests include stale preview/revision scenarios (source present; not run). |
| 13 | Manual SemVer snapshot immutable; save does not create tag. | MISSING | No SemVer snapshot registry or tagging RPC found. |
| 14 | Conflict/stale Main blocks unsafe Merge; failed Merge leaves Main unchanged. | PARTIAL | Preview digest, conflict checks, locks, transaction path and tests exist. Merge format coverage remains partial/fail-closed for some library/component/token cases. |
| 15 | Archive retains snapshots, workflow records, attribution, and activity. | PARTIAL | Branch status supports archive and merge checkpoints are durable. No immutable snapshot registry; several workflow tables cascade on Branch deletion; historical creation from archived source is rejected. |
| 16 | One permission-safe Activity Board covers Main and every Branch. | MISSING | No Project Activity Board query/UI or durable object-level provenance model found. Generic `audit_log` is a transient export buffer, not this feature. |

## Count and interpretation

Across the 16 acceptance scenarios: **1 IMPLEMENTED, 7 PARTIAL, 8 MISSING, 0 NOT VERIFIED** at source level. “Implemented” means source and test cases were inspected; no test was executed in this task. This is a source audit, not release qualification.

## Highest-risk gaps

1. Org Owner/Admin content access and team-derived Project access do not match
   the approved access contract. Do not expose more routes until server checks
   are unified and negative-tested.
2. Main is protected, but the contract requires an explicit direct Main-edit
   exception path. That needs a deliberate authorization design, not a UI-only
   bypass.
3. Review/Handoff lifecycle is not controlled by a Project policy evaluator;
   current endpoint sequencing cannot represent Owner-mandated stages and
   Branch-specific exceptions.
4. Merge correctness is format-dependent. Unsupported cases must keep failing
   closed until covered by data-integrity tests.
5. `audit_log` is a buffer for external archival and garbage collection, not
   an append-only product activity store. Do not build the Activity Board on
   assumptions of indefinite retention.
6. Current Branch metadata lacks a durable immutable SemVer snapshot identity
   and Branch contributor/owner grants.

## Evidence limits

- Current working HEAD and product contract hash were verified locally.
- The #150–#164 issue titles were supplied as verified inputs for this reconciliation. Live remote SHA could not be checked because `git ls-remote` failed with `Recv failure: Connection reset by peer`.
- Tests, browser runs, migrations, builds, lint, and runtime behavior were not executed in this architecture task.
- Historical P0 reports are cited only to locate existing test evidence and known limitations; they are not treated as current runtime results.
