# ADR-02: Review, Handoff, and Merge Policy Evaluation

**Status:** Proposed technical decision for Issue #149
**Baseline:** `6d056c97e3c39a9e4f9f1baa6f38f8781b642c8b`

## Context

The current Review model pins source, target, base revisions, generation, and
preview digest. Review events record assignment and decisions. Handoff records
an assigned developer and the approved Review generation. The Review-backed
merge path requires an approved, current Review and rejects an unaccepted or
stale Handoff when one exists. The model has no Project workflow policy,
Branch-stage selection, Branch-specific exception, or policy-driven bypass
ledger. The Handoff UI is not wired in the frontend at this baseline.

## Decision

Add a server-owned, versioned Project workflow policy and a per-Branch
workflow-instance record. Evaluate required and selected stages on every
transition and immediately before Merge. The policy returns the applicable
stage set, eligible participant constraints, merge actors, bypass actors, and
policy version. Store the evaluated policy version with the Branch workflow
and each exception.

Stage rules:

- Project policy may require Review, Handoff, both, or neither for all Branches
  or a defined Branch class.
- The designer or authorized Branch Owner may select optional stages and
  eligible participants when policy allows it. A Review requester may select
  an eligible UX/UI Designer or the Project Owner as reviewer. The reviewer
  must have access to the Project and the reviewed snapshot. Project policy may
  constrain eligibility or require a specific reviewer, and the interface
  must show the expected reviewer.
- A Branch contributor must not approve their own contribution unless the
  Project Owner explicitly changes the applicable separation-of-duties policy.
- With both stages active, Review approval MUST precede Handoff; the final
  assigned Developer's acknowledgement MUST precede Merge.
- Only the final assigned Developer may acknowledge Handoff. Designer
  selection is the default; Project Owner selection or constraints take
  precedence.
- Branch Owner delegations cannot remove a Project-required stage.
- Project Owner may record an exception for one Branch, including bypassing a
  stage required by the Project Owner's own policy.
- Head of Design or Organization Admin may bypass only when the Project policy
  grants it. Admin visibility does not imply bypass authority.
- Every bypass/exception is append-only, scoped, attributable, and visible in
  Branch history and the Project Activity Board.
- Review and Handoff decisions are bound to immutable content identity. Any
  content or policy change that invalidates approval must make the stage
  ineligible until re-evaluated.
- Direct Main editing is a separate explicit capability. Review/Handoff gates
  do not apply to that write path; Main edit and activity authorization still
  apply.

No mandatory approval quorum or blocking-comment verification is introduced.
The server must recompute policy at Merge time and validate actor
authorization and snapshot identity before accepting Merge. Project/workflow
locking, lock order, and atomic transition strategy are technical proposals;
verify them against the implementation and database behavior before treating
them as established constraints. Client button visibility is presentation only.

## Alternatives

| Alternative | Reason not selected |
|---|---|
| Hard-code Review → Handoff in RPC | Cannot represent optional stages, Project requirements, Branch exceptions, or configurable Head/Admin bypass. |
| Store only booleans on Branch | Loses policy version and reason/actor evidence; ambiguous when Project policy changes. |
| Let the client decide Merge eligibility | A direct RPC caller could bypass the gate. |
| Make Handoff part of Review status | Couples independent lifecycles and obscures who accepted developer work. |

## Trade-offs and compatibility

- Policy evaluation is more complex than a single approval gate, but it keeps
  product rules explicit and auditable.
- Existing Review/Handoff rows can be mapped to a legacy policy version during
  migration. Do not retroactively claim that old records passed stages that
  did not exist.
- Existing `merge-approved-logos-branch-review` remains available behind the
  feature flag only if it delegates to the new policy evaluator. No parallel
  policy path is allowed.
- UI requires policy setup, stage progress, developer assignment, exception
  review, and clear blocking reasons.

## Migration and rollout

1. Add versioned Project policy and Branch workflow tables additively.
2. Define a compatibility policy for current Review-backed merges; preserve
   current fail-closed behavior while no policy exists.
3. Add transition service shared by Review, Handoff, bypass, and Merge RPCs.
4. Add role eligibility, Owner-specific Branch exception, and append-only
   policy event records.
5. Add frontend integration only after API outputs are stable.
6. Test policy edits racing Review/Handoff/Merge, stale snapshots, unauthorized
   bypass, and direct Main edits.

Rollback turns the feature gate off; it must not delete Review/Handoff history.

## Risks

- Project policy changes concurrent with Merge can change eligibility unless
  policy version and Project lock are checked transactionally.
- Existing Handoff API requires an approved Review, which may conflict with an
  approved Handoff-only workflow. A migration/transition contract is needed.
- The product contract says Owner can bypass their own policy. The UI and logs
  must make this exceptional action visible without creating an unlogged
  superuser path.
- Handoff assignment eligibility and developer role definitions require a
  fixed-role capability registry.

## Proposed validation

State-machine tests for all stage combinations; negative authorization tests
for Branch Owner, contributor, Head, Admin, and Project Owner; concurrent
policy-change-vs-merge tests; stale content tests; audit persistence checks;
and browser acceptance for blocked/ready/exception states. Not run in this
discovery task.
