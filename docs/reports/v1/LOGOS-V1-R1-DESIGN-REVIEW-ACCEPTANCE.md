# LOGOS V1 — R1 Design Review Acceptance

Status: **ACCEPT (scoped to isolated native qualification)**.

Baseline: `952d605f559117edf8afc13098148dd5801d9410`
R1 candidate: `933442e262` (this branch, `logos/v1-r1r2-design-review-handoff`)
Report commit: the commit that adds this file.

## 1. What the review model already provided

The Branch Review decision engine was already committed on the baseline and is
independently exercised here against a real PostgreSQL database:

- `create-logos-branch-review` pins the server-computed preview context
  (source/target/base revisions, merge-base identity, preview digest).
- `assign-logos-branch-review-reviewer`, `request-logos-branch-review-changes`,
  `resubmit-logos-branch-review`, `approve-logos-branch-review`,
  `cancel-logos-branch-review` and `merge-approved-logos-branch-review`.
- Staleness is derived, never persisted: an approval is effective only while
  the pinned context still equals the live branch pair and the reviewer still
  holds a direct Project owner/admin grant.
- Authorization is fail-closed behind `:logos-branches` and
  `:logos-branch-reviews`; only a direct Project owner/admin may approve, and a
  requester cannot approve their own review.

This already satisfies four of the five required R1 scenarios: initiate a
review against a specific persisted revision, track decisions, distinguish a
reviewed revision from a subsequently edited one, and prevent unauthorized
modification of review state.

## 2. Gap closed by R1

The missing scenario was **attach feedback to identifiable design context**. A
review decision recorded an approval but not what the reviewer saw. Native
comment threads already anchor feedback to a page, point and frame, so R1 lets
a thread record the review it belongs to and the submission generation it was
raised against.

- Migration `0166-add-logos-branch-review-comments.sql` adds nullable
  `comment_thread.review_id` (FK to `logos_branch_review`, `ON DELETE CASCADE`)
  and `comment_thread.review_generation`, plus a partial index. Additive and
  nullable: comments created without a review keep their current shape.
- `create-comment-thread` accepts an optional `review-id`. When present the
  server fails closed unless the caller is the requester, the assigned reviewer
  or a direct Project owner/admin; the target file is the review's source
  working file; and the review is `open` or `changes-requested`. The thread then
  stores `review_id` and `review_generation`.
- Feedback is recovered through the existing native comment read path
  (`get-comment-threads`), which returns `ct.*` including the new columns.

No new state machine or permission contract was invented: the review lifecycle
is unchanged, and feedback reuses the native comment primitive and its existing
read/comment permissions.

## 3. Files

- `backend/src/app/migrations/sql/0166-add-logos-branch-review-comments.sql`
- `backend/src/app/migrations.clj`
- `backend/src/app/rpc/commands/logos_branch_reviews.clj`
  (`assert-review-comment-allowed!`)
- `backend/src/app/rpc/commands/comments.clj` (optional `review-id` binding)
- `backend/test/backend_tests/rpc_logos_branch_reviews_test.clj`

## 4. Independent execution

Environment: isolated PostgreSQL 18 on `127.0.0.1:5544` (database
`penpot_test`, trust auth) and Valkey on `127.0.0.1:6381`; migrations applied by
the test system on init. JDK 27.

```
export PENPOT_TEST_DATABASE_URI="postgresql://127.0.0.1:5544/penpot_test"
export PENPOT_TEST_DATABASE_USERNAME="navidrezadoost"
export PENPOT_TEST_DATABASE_PASSWORD=""
export PENPOT_TEST_REDIS_URI="redis://127.0.0.1:6381/1"
export PENPOT_FLAGS="enable-backend-asserts"
clojure -M:dev:test --focus backend-tests.rpc-logos-branch-reviews-test
```

Results (real database, no mocked RPC):

| Suite | Tests | Assertions | Failures |
|---|---|---|---|
| Review + R1 feedback | 24 | 160 | 0 |
| Branches (regression) | 55 | 359 | 0 |
| Comments (regression) | 10 | 158 | 0 |

The five new R1 tests prove, end to end: feedback binding to the reviewed
revision; recovery with review binding and design context intact; generation
tracking across a resubmission; and the wrong-revision, unauthorized and
terminal-review denials.

## 5. Verdict and remaining limits

**R1 Design Review: ACCEPT**, scoped to isolated native qualification.

Limits that do not block this scoped acceptance but remain open:

- No reviewer-facing frontend surface yet for review-linked comments; R1
  delivers the backend command and recovery path only.
- Realtime websocket delivery of a review-linked comment is not separately
  tested; persistence and recovery are.
- Invited-user private alpha stays CONDITIONAL on the existing HT1-F5-F1 and
  AUTH-PO1 gates; this report does not upgrade them.
