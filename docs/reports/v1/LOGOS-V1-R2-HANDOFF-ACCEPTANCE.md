# LOGOS V1 — R2 Handoff Acceptance

Status: **ACCEPT (scoped to isolated native qualification)**.

Baseline: `952d605f559117edf8afc13098148dd5801d9410`
R2 candidate: `1ecc6602c1` (this branch, `logos/v1-r1r2-design-review-handoff`)
Report commit: the commit that adds this file.

## 1. What R2 adds

Handoff follows an approved Branch Review and precedes the Main merge when
policy requires it (approved product decision PD-HANDOFF-06). R2 binds a
handoff to the exact revision the review approved and records an explicit
developer acknowledgment. It grants no merge right.

- Migration `0167-add-logos-branch-handoff.sql` adds `logos_branch_handoff`,
  which pins `review_id`, `file_id`, `source_branch_id`, `generation`,
  `source_revn`, `base_snapshot_id` and `preview_digest`, plus the
  inspection/development `spec`, `artifact_status`/`artifact_reference`,
  `developer_id`, status and acknowledgment fields. Additive: empty table keeps
  native query results identical.
- `create-logos-branch-handoff` copies the review's pinned context (never a
  client value) and requires an approved, non-stale review. Only the requester
  or a direct Project owner/admin may create it.
- `assign-logos-branch-handoff-developer` (manager only) resolves an active
  profile with project access and moves a draft to `requested`.
- `acknowledge-logos-branch-handoff` (assigned developer only) records the
  explicit acknowledgment, and only while the handoff still matches the
  approved revision.
- `get-logos-branch-handoff` / `get-logos-branch-handoffs` return the handoff
  with derived staleness.

Staleness is derived from the live review, never persisted: a handoff is stale
when its review is missing, no longer approved, has a different generation, or
has advanced (the same derived blockers the review uses).

Artifact verification is honest about its limits: `verified` requires a
reference, and the default `not-verified` records that no artifact evidence is
attached. R2 does not claim that the F5 export artifact has been verified.

## 2. Files

- `backend/src/app/migrations/sql/0167-add-logos-branch-handoff.sql`
- `backend/src/app/migrations.clj`
- `backend/src/app/rpc/commands/logos_branch_reviews.clj` (handoff commands)
- `backend/test/backend_tests/rpc_logos_branch_reviews_test.clj`

## 3. Independent execution

Same isolated environment as R1 (PostgreSQL 18 on `127.0.0.1:5544`, Valkey on
`127.0.0.1:6381`, JDK 27). The focused suite runs the review, R1 feedback and
R2 handoff tests together:

```
clojure -M:dev:test --focus backend-tests.rpc-logos-branch-reviews-test
```

| Suite | Tests | Assertions | Failures |
|---|---|---|---|
| Review + R1 feedback + R2 handoff | 29 | 194 | 0 |

The five new R2 tests prove, end to end: binding to the approved revision with
the pinned context copied from the review; draft→requested→acknowledged
transitions; reload with traceability intact; staleness after a branch edit
(and refusal to acknowledge a stale handoff); invalid-access denials; and the
verified-artifact reference rule. A separate assertion confirms that
acknowledging a handoff never changes the review status (no merge right).

## 4. Verdict and remaining limits

**R2 Handoff: ACCEPT**, scoped to isolated native qualification.

Limits that do not block this scoped acceptance but remain open:

- The full ADR blocker loop (developer opens blocker → designer resolves →
  developer verifies → `accepted`) is not implemented; R2 delivers
  draft/requested/acknowledged plus derived staleness.
- Artifact verification against the F5 export candidate is **NOT VERIFIED**:
  no accepted artifact evidence exists yet, so `verified` is only recorded when
  a caller supplies a reference.
- No developer-facing frontend surface yet; R2 delivers the backend commands
  and recovery path.
- Reload is proven at the RPC/persistence layer; a full browser reload against
  a running backend is not part of this scoped run.
