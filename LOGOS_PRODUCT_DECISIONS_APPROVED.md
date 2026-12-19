# LOGOS Approved Product Decisions

**Status:** Approved product decisions
**Approved by:** Product Owner
**Approval date:** 2026-12-18
**Product area:** Organizations, projects, teams, access, branches, design review, developer handoff, merge, and activity history
**Language:** English
**Source proposal:** `LOGOS_Organization_Project_Branching_Architecture_FA.md` (2026-11-29)

## 1. Purpose and authority

This document records the approved product behavior for Logos organization and
design collaboration workflows. It replaces conflicting or unresolved product
choices in the source proposal. It is the product decision record for future
requirements, architecture decisions, implementation, and acceptance review.

Approval of these product rules does not by itself approve a particular
database schema, API, migration, user interface, or release. Technical design
must preserve the rules here and document any implementation constraint before
changing the approved behavior.

The terms **MUST**, **MUST NOT**, **SHOULD**, and **MAY** express requirement
strength. They describe the product contract, not a claim that the current
source code already implements it.

## 2. Product principles

1. Logos MUST use the existing Penpot editor and native document model. It MUST
   NOT create a parallel design editor or store a second authoritative copy of
   pages, shapes, or components.
2. Access MUST be checked by the server for every protected operation. Hiding a
   control in the interface is not an access rule.
3. Organization membership alone MUST NOT grant access to every project.
   Project access is granted explicitly to a person or through a team that has
   itself been granted access to that project.
4. Roles are a fixed product-defined set. Users MUST NOT receive arbitrary
   per-user permission toggles. Explicit branch delegations and Main-edit
   grants are scoped capabilities governed by the rules in this document.
5. Branch review and handoff gates MUST be enforced by the server whenever the
   project policy requires them. A client-side state or hidden button is not
   sufficient enforcement.
6. Activity and attribution records MUST remain available after a branch is
   merged or archived, subject to the viewer's current access rights.

## 3. Organization, project, team, and access model

### 3.1 Organizations and projects

- A user MAY create an Organization. Its creator becomes its initial Owner.
- An Organization MAY contain multiple Projects and Teams.
- A Project MUST belong either to one Organization or to no Organization
  (standalone). It MUST NOT belong to multiple Organizations at once.
- A standalone Project has its own Owner, members, and project-local teams.
- A Project MAY be transferred between standalone and Organization scope only
  through an explicit, authorized, auditable operation. A transfer MUST NOT
  silently orphan files, teams, memberships, or access grants.
- An Organization Team MAY be assigned to a Project in the same Organization.
  A Team from another Organization MUST NOT be assigned to that Project.
- A standalone Project MAY use project-local teams. A Team has one home scope;
  cross-Organization or multi-home Teams are outside the approved first
  version.
- A person MAY be granted access directly to an Organization Project without
  becoming a general Organization member. That grant MUST NOT expose the
  Organization directory or other Projects.

### 3.2 Organization and project access

- Organization membership does not by itself grant content access to a
  Project.
- A person receives Project access through an explicit direct Project grant or
  through an active Team-to-Project grant for a Team of which that person is an
  active member.
- A direct person-level Project role takes precedence over role grants received
  through Teams. Team grants MUST be explicitly attached to the Project; mere
  membership in a Team or Organization is insufficient.
- When multiple active Team grants apply, the resolver MUST produce one
  deterministic effective role from the fixed role hierarchy. It MUST NOT
  combine unrelated capabilities in a way that creates an undeclared custom
  role. The effective role and its source MUST be visible to authorized
  administrators.
- Removing or suspending a membership or grant MUST stop future access through
  RPC, editor connections, exports, previews, and other protected routes.
  Existing activity history remains attributable and access-controlled.

### 3.3 Administrative visibility

- Organization Owners and Organization Admins have full access to the content
  of Projects in their Organization, including Projects where they are not
  direct Project members.
- Project Owners have full authority over their Project, subject to the
  explicit Main-edit and workflow policy rules below.
- Governance access and design participation are distinct. Full administrative
  visibility does not automatically make an administrator a Branch
  contributor, reviewer, handoff developer, or editor of Main.
- A standalone Project has no Organization Owner or Organization Admin above
  it; its Project Owner governs it.

## 4. Roles and responsibility

### 4.1 Approved role decisions

- `PRODUCT_DESIGNER` is removed. It MUST NOT appear as a supported role in the
  first version.
- `UX_UI_DESIGNER` remains. A UX/UI Designer MAY create or contribute to a
  Branch, request a Design Review, and select a reviewer as allowed by the
  Project policy.
- `UX_RESEARCHER` remains in the first version. Its access MUST be limited by
  an explicit fixed capability definition. The role name alone MUST NOT imply
  Branch merge or Main-edit authority.
- `HEAD_OF_DESIGN`, `DEVELOPER`, Organization Owner/Admin, and Project Owner
  remain distinct responsibilities. A role name alone MUST NOT silently grant
  every workflow capability.

### 4.2 Reviewer selection

- A designer requesting a Design Review MAY select any eligible UX/UI Designer
  or the Project Owner as the reviewer.
- A reviewer MUST have access to the relevant Project and review snapshot.
- A Branch contributor MUST NOT approve their own contribution unless the
  Project Owner explicitly changes the applicable separation-of-duties policy.
- Project policy MAY constrain reviewer eligibility or require a specific
  reviewer. The interface MUST show who is expected to review.

### 4.3 Fixed roles and delegated capabilities

- The product MUST use fixed role definitions rather than user-configurable
  permission switches.
- A Branch Owner MAY grant specific Branch-level capabilities to a Branch
  contributor, including permission to request a review, select or assign
  workflow participants where policy allows, or execute a merge where policy
  allows.
- A Branch delegation applies only to that Branch and MUST NOT grant access to
  other Projects or to Main.
- Project policy has precedence over Branch-level delegation. A delegation
  MUST NOT bypass a required stage or an explicit Project restriction unless
  the Project Owner has authorized that exception.

## 5. Project and Branch ownership

- The Project is the durable administrative scope for its files and Main.
- A Branch has one accountable Branch Owner. The Branch Owner is responsible
  for its workflow and may manage its contributors and Branch-scoped
  delegations.
- A contributor's work on a Branch does not make that person its owner.
- A Branch Owner MAY delegate selected actions to contributors. Delegation is
  explicit, revocable, recorded in activity history, and bounded by Project
  policy.
- Project Owners retain authority to set or change Project workflow policy and
  to grant a per-Branch exception.
- Branch closure or archive MUST NOT remove the Project, Main, snapshots,
  reviews, handoffs, comments, or activity history.

## 6. Main editing

- Main is the Project's primary design line.
- A Project Owner MAY grant a person or role permission to edit Main directly
  or to work directly on Main, without first creating a Branch.
- Direct Main editing is a separate capability. It MUST be granted explicitly
  and checked by the server.
- Review and Handoff gates apply to Branch-to-Main merge workflows. They do not
  apply to a user who has been granted direct Main-edit access. Direct Main
  editing is otherwise unrestricted by those workflow stages.
- Direct Main edits MUST still create activity records identifying the actor,
  the affected design object or scope, the action, and when it occurred.
- Direct Main access MUST NOT be inferred from Branch ownership, Branch
  contribution, reviewer assignment, Handoff assignment, or Organization
  membership alone.

## 7. Branches, snapshots, and version labels

- A Branch MAY be created from Main or from an accessible historical snapshot
  of another Branch.
- A Branch has a stable identity, a human-readable name, an accountable owner,
  and zero or more contributors.
- Branch working revisions are distinct from product version labels.
- SemVer labels are created manually by an authorized user for meaningful
  snapshots. Every save MUST NOT automatically create a SemVer version.
- A SemVer label identifies an immutable snapshot. Once published, that label
  MUST NOT be reassigned to different content.
- Snapshot lineage MUST identify its source Branch or Main snapshot and its
  base. Branch renames MUST NOT break snapshot identity or lineage.
- Main release labels and Branch labels MAY use separate namespaces, but each
  label MUST unambiguously identify one immutable snapshot within its scope.
- A Branch MAY be created from a historical snapshot even after its source
  Branch has been merged or archived, provided the requester has access.

## 8. Review, Handoff, and merge workflow

### 8.1 Per-Branch stage selection

- A Branch workflow MAY include Design Review, Developer Handoff, both stages,
  or neither, unless Project policy makes one or both mandatory.
- By default, the designer or authorized Branch Owner selects which optional
  stages apply and selects eligible participants.
- Project Owner policy may require Design Review, Handoff, or both for every
  Branch or a defined class of Branches.
- A required stage cannot be removed or bypassed by a Branch Owner or ordinary
  contributor.

### 8.2 Stage order and completion

- If both Design Review and Handoff are required, the order is:

  1. Design Review is requested and approved.
  2. Developer Handoff is completed and acknowledged.
  3. Merge becomes eligible, subject to remaining authorization and conflict
     checks.

- If only Design Review is required, Merge becomes eligible after approval and
  other merge checks pass.
- If only Handoff is required, Merge becomes eligible after Handoff is
  acknowledged and other merge checks pass.
- If neither stage is required, Merge may proceed after authorization,
  snapshot freshness, and conflict checks pass.
- A selected or required Design Review MUST be approved before a subsequent
  Handoff can begin when both stages apply.
- A selected or required Handoff MUST be completed before Merge. The Merge
  action MUST remain unavailable while that Handoff is incomplete.
- A Handoff is acknowledged only by its assigned developer. By default, the
  designer requesting the Handoff selects that developer. The Project Owner
  MAY select the developer directly or constrain who may be selected.
- The assigned developer may be the person selected by the designer or a
  different person selected by the Project Owner. Only the final assigned
  developer may acknowledge that Handoff.
- Handoff approval does not grant merge permission or Main-edit access.

### 8.3 Review freshness and stage invalidation

- Review decisions and Handoff acknowledgements apply to a specific immutable
  snapshot or content digest.
- Any content change that changes the reviewed snapshot MUST make the prior
  approval stale for the changed content. A new review or handoff confirmation
  is required where Project policy says the stage applies.
- Merge MUST verify that the source snapshot matches the approved and handed-off
  snapshot.
- A change to Main after the merge preview MUST trigger a new validation
  against the current Main revision.

### 8.4 Merge authority

- The Project Owner defines who may execute Merge and whether a Head of Design
  may do so.
- A Head of Design may execute or bypass an applicable workflow stage only
  when the Project Owner's policy grants that authority.
- A Branch Owner or contributor may execute Merge only when explicitly
  delegated and when Project policy allows it.
- Organization Admin status alone does not grant Merge authority. An
  Organization Admin may exercise a bypass only when the Project Owner has
  enabled that authority.
- The Project Owner may bypass or remove stages for a specific Branch, even
  when the Project's default policy requires those stages. The exception MUST
  be scoped to the Branch, recorded, and visible in its history.
- Every bypass MUST identify the actor, affected stage, reason when required
  by policy, and time. A bypass MUST NOT erase prior review or handoff records.
- Merge authorization does not remove conflict, snapshot-integrity, or data
  validation checks.

### 8.5 Merge behavior and conflicts

- Merge applies a Branch snapshot to Main only after authorization and all
  required workflow stages pass or receive an authorized exception.
- The system MUST detect stale Main revisions and conflicting design changes.
- Conflicts MUST block an unsafe automatic merge until resolved through an
  approved process.
- Merge MUST be atomic from the user's perspective. A failed attempt MUST NOT
  leave Main partially updated.
- Merge MUST preserve Branch lineage, contributor attribution, review and
  handoff records, and activity history.
- A successful merge does not automatically delete the Branch.

## 9. Workflow policy and exceptions

- The Project Owner controls Project-level workflow policy, including whether
  Design Review and Handoff are required, who may select participants, who may
  execute Merge, and which roles may bypass stages.
- A Project policy MAY require a stage for every Branch or for specified
  Branches or conditions.
- The Project Owner may create a scoped exception for a specific Branch. This
  exception can remove or bypass the applicable stage for that Branch only.
- Branch-level choices and grants cannot weaken a stricter Project policy.
- The policy in force and any exception MUST be recorded with the Branch
  workflow so that a later viewer can understand why Merge was allowed.
- Policy changes MUST NOT silently turn a previously approved snapshot into an
  approved version of different content.

## 10. Activity Board and attribution

- The product MUST provide one unified Activity Board for a Project that
  includes activity on Main and all of its Branches.
- The board MUST make it possible to determine who worked on what. A design
  edit event MUST identify the affected page, shape, component, or other stable
  design-object identity when one exists; otherwise it MUST identify the
  narrowest available file or page scope. Events MUST identify the actor,
  action, target Branch or Main, and timestamp.
- The board MUST include, where applicable, Branch creation and archive,
  contributor and permission changes, direct Main edits, review requests and
  decisions, Handoff assignment and acknowledgement, policy exceptions,
  merge attempts, conflicts, and successful merges.
- Events MUST be append-only from the product user's perspective. Correcting
  an event MUST create a new auditable event rather than silently rewriting
  history.
- Merging or archiving a Branch MUST NOT remove its activity from the board.
- Activity visibility MUST follow current Project and Organization access
  rules. A user who loses access MUST NOT keep access to protected project
  history through a cached link or stale session.
- The board MUST distinguish actual activity from current ownership or
  assignment. A Branch Owner, reviewer, or Handoff developer MUST NOT be shown
  as having made design edits they did not make.
- Object-level provenance SHOULD remain available from the relevant design
  object or history view and link to the unified Project Activity Board.

## 11. Branch closure and retention

- Closing or deleting a Branch means archiving it from the active Branch list;
  it does not mean physical deletion of its snapshots or workflow records.
- Archived Branches and snapshots remain available to users who are authorized
  to view them.
- A new Branch MAY start from an accessible archived snapshot.
- Archiving does not cancel or erase completed approvals, comments, handoffs,
  merge records, or activity events.
- Retention and permanent data removal are separate administrative policies
  and are outside the meaning of the Branch archive action.

## 12. User experience requirements

- The Project and file workspace SHOULD show Main, Branches, Reviews,
  Handoffs, and History in a consistent navigation model.
- A Branch view SHOULD show its owner, contributors, delegated capabilities,
  source snapshot, current revision, selected workflow stages, reviewer,
  assigned developer, stage status, and merge eligibility.
- When a stage is required and incomplete, the interface MUST explain the
  blocking stage and MUST NOT present Merge as available.
- When a stage is optional, the interface SHOULD make its selection and
  consequences clear before the workflow begins.
- A bypass or Project Owner exception MUST be visible in the Branch history
  and Activity Board.
- Direct Main editors SHOULD see that Main is the active target and should be
  able to review their recorded activity.
- Permission errors, stale reviews, stale handoffs, conflicts, archived
  branches, and unavailable resources MUST have distinct states.

## 13. Security, privacy, and reliability requirements

- All Organization, Project, Team, file, Branch, snapshot, review, Handoff,
  merge, and history operations MUST enforce server-side scope authorization.
- Deep links, exports, previews, thumbnails, editor connections, and APIs MUST
  apply the same effective access rules.
- Handoff notifications and reviewer notifications MUST NOT reveal protected
  project names, content, or comments to unauthorized users.
- Revoked or expired access MUST be checked again when an operation is
  performed; cached UI state is not authoritative.
- Merge operations MUST use concurrency checks and preserve Main integrity.
- Audit and activity records MUST not include secrets or expose content beyond
  the viewer's authorization.

## 14. Product acceptance criteria

The product is not compliant with this decision record until the following
scenarios work through the real application and server APIs:

1. An Organization member without a Project grant cannot read the Project's
   files, Branches, previews, exports, or Activity Board.
2. An Organization Owner or Admin can access content in that Organization's
   Projects without a separate Project membership, while their access is still
   recorded as administrative access.
3. A direct Project role takes precedence over an active Team-derived role;
   removing the direct role causes the valid Team grant to be resolved
   deterministically.
4. A UX/UI Designer can request review and select an eligible UX/UI Designer
   or Project Owner as reviewer.
5. A UX Researcher is present as a supported first-version role, and its
   explicit fixed capability definition does not infer merge or Main-edit
   rights from the role name.
6. A Branch contributor cannot manage another Branch or edit Main unless
   separately granted the relevant capability.
7. If both Review and Handoff are required, the system enforces Review approval
   before Handoff, and Handoff acknowledgement before Merge.
8. Only the assigned Handoff developer can acknowledge it. The designer may
   select that person by default; Project Owner selection or restrictions take
   precedence.
9. A Branch Owner cannot remove a required stage. The Project Owner can record
   a Branch-specific exception, including for a stage required by the
   Project Owner's own policy.
10. A Head of Design or Organization Admin cannot bypass stages unless Project
    policy explicitly grants that capability.
11. A user with direct Main-edit permission can edit Main without Review or
    Handoff, and the Activity Board records the actual actor and affected
    target.
12. A change after review or handoff makes the relevant approval stale for the
    changed snapshot.
13. A manually tagged SemVer snapshot is immutable; an ordinary save does not
    create a SemVer tag.
14. A conflict or stale Main revision prevents unsafe Merge, and a failed Merge
    leaves Main unchanged.
15. Archiving a Branch preserves its snapshots, workflow records, attribution,
    and Activity Board entries.
16. A Project viewer can use one Activity Board to inspect work on Main and
    every Branch, subject to current authorization.

## 15. Decisions that remain implementation design work

The following items are technical design choices, not open product decisions:

- the database representation of roles, grants, Branch delegations, workflow
  policies, exceptions, snapshots, and activity events;
- the exact role hierarchy used to resolve multiple eligible Team grants;
- API and RPC names, transaction boundaries, concurrency controls, and
  migration order;
- how native Penpot revisions map to immutable product snapshots and SemVer
  labels;
- how object identity is preserved across edits, Branch copies, and Merge;
- retention, pagination, filtering, and export behavior for the Activity
  Board;
- the visual layout and exact interaction design of review, handoff, merge,
  and history interfaces.

These design choices MUST satisfy the approved behavior above. If a technical
constraint appears to require a product rule change, the product decision
record MUST be updated and re-approved before implementation relies on that
change.
