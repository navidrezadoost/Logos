# Logos Approved Decisions Implementation Roadmap

**Issue:** [#149](https://github.com/navidrezadoost/Logos/issues/149)
**Baseline:** `6d056c97e3c39a9e4f9f1baa6f38f8781b642c8b`
**Scope:** dependency-driven technical plan; no runtime changes in Issue #149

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

## Dependency plan

Hard prerequisites are listed separately from coordination. Parallel discovery may start early, but protected behavior must use the completed authorization and policy contracts before release.

| Issue | Workstream | Hard prerequisites | Coordinate or parallel discovery | Acceptance focus |
|---|---|---|---|---|
| #149 | Traceability matrix and ADRs | Canonical source audit and approved product decisions | Establish verified issue map and technical boundaries | CTO accepts the source assessment and architecture decisions |
| #150 | Effective Project authorization and Team-derived roles | None | Inventory every protected route; preserve native standalone access | Deterministic single role, direct grant precedence, server-side grant/revoke checks, route denial coverage |
| #151 | Organization Owner/Admin Project content access | #150 authorization semantics | Define visibility separately from workflow participation | Owner/Admin can access Project content without implicit Merge or Main-edit rights |
| #152 | Explicit direct Main editing | #150 | Coordinate event attribution and activity contract with #160 | Explicit Main-edit grant; Review/Handoff do not gate direct Main writes; actor and target are recorded |
| #153 | Configurable Review/Handoff policy and Merge eligibility | #150 | Coordinate participant capabilities and Branch authority with #154/#157 | Server policy supports Review only, Handoff only, both, neither, and scoped Project Owner exceptions |
| #154 | Review eligibility and snapshot-bound decisions | #153 policy contract; #158 snapshot identity contract | Coordinate role eligibility with #150 and Branch delegation with #157 | Eligible reviewer and decision bound to immutable content identity; stale content invalidates approval |
| #155 | Assigned Developer Handoff acknowledgement | #153 policy contract; #158 snapshot identity contract | Coordinate eligible developer selection with #150/#157 | Assigned Developer acknowledgement is required when policy selects Handoff; decision binds to content identity |
| #156 | Developer Handoff workspace UI | #155 backend contract | Coordinate shared stage display and blockers with #153/#154 | UI reflects server eligibility, assignment, acknowledgement, and blocking reason |
| #157 | Branch Owner, contributors, scoped delegations | #150 authorization semantics | Coordinate precedence with #153; Project policy overrides Branch delegation | Owner differs from creator/contributor; scoped delegation cannot exceed Project policy |
| #158 | Immutable manual SemVer snapshots | Native persistence and recoverability investigation | Coordinate identity binding with #154/#155 and historical use with #159 | Prove content recovery and stable identity before enabling immutable labels |
| #159 | Branch archive and historical snapshot creation | #158 snapshot retention and identity | Coordinate lifecycle and retention rules with #162 | Archived history remains recoverable and can seed a Branch under current ACL |
| #160 | Durable Project activity and object attribution | Authenticated actor and object attribution model | Design can run in parallel; coordinate Main edits with #152 and lifecycle events with all workstreams | Durable server-authored events preserve actual actor, action, target, and time |
| #161 | Unified Project Activity Board | #160 durable event/query contract; #150 ACL | Coordinate Main and Branch coverage with #152/#157 | One ACL-filtered board covers Main and all Branches, with object history where available |
| #162 | Organization/Project/Team lifecycle and scope transfer | #150 authorization semantics; #151 visibility semantics | Preserve authorization, lineage, and retention invariants established by relevant preceding work | Scope transfer and lifecycle changes preserve grants, lineage, retained history, and auditability |
| #163 | Native Component/Token merge qualification | Approved merge policy and snapshot contracts from #153/#158 | Coordinate with existing native merge implementation and fail-closed paths | Qualify supported native Component/Token merges without weakening integrity or rollback |
| #164 | CI, governance, and release readiness | Relevant implementation workstreams complete with evidence | Integrate migration, security, browser, restore, and operational evidence | Engineering baseline and release-readiness evidence covers approved scenarios |

## Dependency view

```mermaid
flowchart TD
  I149[#149 Architecture ADRs] --> I150[#150 Effective authorization]
  I150 --> I151[#151 Owner/Admin content access]
  I150 --> I152[#152 Direct Main editing]
  I150 --> I153[#153 Workflow policy and Merge eligibility]
  I150 --> I157[#157 Branch ownership and delegation]
  I153 --> I154[#154 Review eligibility and binding]
  I153 --> I155[#155 Developer Handoff acknowledgement]
  I154 --> I156[#156 Handoff workspace UI]
  I155 --> I156
  I158[#158 Immutable SemVer snapshots] --> I154
  I158 --> I155
  I158 --> I159[#159 Archive and historical Branches]
  I153 --> I163[#163 Native Component/Token merge qualification]
  I158 --> I163
  I150 --> I160[#160 Durable activity and attribution]
  I152 -. coordination .-> I160
  I160 --> I161[#161 Activity Board]
  I150 --> I162[#162 Lifecycle and scope transfer]
  I151 --> I162
  I151 --> I164[#164 CI and release readiness]
  I152 --> I164
  I153 --> I164
  I154 --> I164
  I155 --> I164
  I156 --> I164
  I157 --> I164
  I158 --> I164
  I159 --> I164
  I160 --> I164
  I161 --> I164
  I162 --> I164
  I163 --> I164
```

#162 must preserve the authorization, lineage, and retention invariants that apply to each lifecycle operation; it is not a blanket prerequisite for unrelated feature work. #152 and #160 coordinate on event attribution, while activity discovery can proceed in parallel. #163 consumes workflow and snapshot contracts without replacing native Penpot persistence.

## Architecture and release checks

- **Authorization:** direct and Team-derived grants, fixed role precedence, Organization Owner/Admin visibility, cross-Organization denial, revocation races, and content routes including export, WebSocket, thumbnail, preview, and fonts.
- **Workflow:** all four stage combinations, Branch-specific Project Owner exceptions, unauthorized bypass denial, assigned Developer acknowledgement, stale decisions, and policy changes racing Merge. Do not impose a quorum or blocking-comment verification requirement.
- **Snapshots:** deterministic content identity, manual SemVer uniqueness, immutable labels, lineage, media/library references, garbage-collection recovery, and restore proof.
- **Merge:** native page/shape/Component/Token/library cases, conflicts, stale revisions, atomic rollback, concurrent merges, and authorization revocation. Unsupported cases remain fail-closed.
- **Activity:** authenticated actor correctness, event durability/idempotency, ordering, object identity across Branch/Merge, archive retention, ACL after revocation, and pagination. A transactional outbox remains a proposal until implementation is verified.
- **Release:** backup and restore checks, migration evidence, rollback validation, feature flags off by default, browser acceptance, and issue #164 governance evidence.

## Next step

After CTO acceptance of Issue #149, begin the #150 authorization route inventory and resolver design. Do not begin Issue #150 implementation before acceptance.
