-- P0-013B: Branch Review & Approval foundation.
--
-- A review request binds one Branch -> Main comparison to the exact preview
-- context the server computed: branch identities, working file ids, the
-- source/target/base revisions, the selected merge-base identity and the
-- preview digest. Approval only records permission to merge that immutable
-- context; it never mutates the target file.
--
-- Staleness is derived, never persisted: an approval is effective only while
-- the pinned context still equals the current branch pair state and the
-- assigned reviewer still holds a direct Project owner/admin grant. This
-- keeps revocation and branch movement authoritative without a background
-- writer.
--
-- Additive only: no existing table or column changes. A database without
-- reviews keeps every native query result identical because both tables stay
-- empty.

CREATE TABLE logos_branch_review (
  id                 uuid PRIMARY KEY,

  -- Lineage root shared by source and target.
  file_id            uuid NOT NULL REFERENCES file(id) ON DELETE CASCADE,

  source_branch_id   uuid NOT NULL REFERENCES logos_branch(id) ON DELETE CASCADE,
  target_branch_id   uuid NOT NULL REFERENCES logos_branch(id) ON DELETE CASCADE,

  -- Identity attribution. Survives profile purge as NULL.
  requester_id       uuid NULL REFERENCES profile(id) ON DELETE SET NULL DEFERRABLE,
  reviewer_id        uuid NULL REFERENCES profile(id) ON DELETE SET NULL DEFERRABLE,

  status             text NOT NULL DEFAULT 'open',

  -- Submission generation. Increments on every resubmission so an approval
  -- never carries over to a newer submission.
  generation         integer NOT NULL DEFAULT 1,

  -- Pinned authoritative preview context.
  source_file_id     uuid NOT NULL REFERENCES file(id) ON DELETE CASCADE,
  target_file_id     uuid NOT NULL REFERENCES file(id) ON DELETE CASCADE,
  source_revn        bigint NOT NULL,
  target_revn        bigint NOT NULL,
  base_revn          bigint NOT NULL,
  base_kind          text NOT NULL,
  merge_history_id   uuid NULL,
  base_snapshot_id   uuid NULL,
  preview_digest     text NOT NULL,

  submitted_at       timestamptz NOT NULL DEFAULT now(),
  decided_at         timestamptz NULL,
  decided_by         uuid NULL REFERENCES profile(id) ON DELETE SET NULL DEFERRABLE,
  created_at         timestamptz NOT NULL DEFAULT now(),
  modified_at        timestamptz NOT NULL DEFAULT now(),

  CONSTRAINT logos_branch_review__status_valid
    CHECK (status IN ('open', 'changes-requested', 'approved', 'cancelled')),
  CONSTRAINT logos_branch_review__generation_positive
    CHECK (generation > 0),
  CONSTRAINT logos_branch_review__base_kind_valid
    CHECK (base_kind IN ('fork', 'merge')),
  CONSTRAINT logos_branch_review__distinct_branches
    CHECK (source_branch_id <> target_branch_id),
  CONSTRAINT logos_branch_review__revns_valid
    CHECK (source_revn >= 0 AND target_revn >= 0 AND base_revn >= 0)
);

-- One review per source/target pair and submission generation. Generations
-- are monotonic per pair, so a cancelled review can be replaced by a new one
-- while a duplicate active request cannot be created for the same generation.
CREATE UNIQUE INDEX logos_branch_review__pair_generation__idx
    ON logos_branch_review (source_branch_id, target_branch_id, generation);

CREATE INDEX logos_branch_review__source__idx
    ON logos_branch_review (source_branch_id, created_at DESC);

CREATE INDEX logos_branch_review__reviewer__idx
    ON logos_branch_review (reviewer_id)
 WHERE reviewer_id IS NOT NULL;

-- Durable decision history. Every lifecycle transition appends one row so
-- the approval trail survives later status changes.
CREATE TABLE logos_branch_review_event (
  id                 uuid PRIMARY KEY,
  review_id          uuid NOT NULL REFERENCES logos_branch_review(id) ON DELETE CASCADE,
  actor_id           uuid NULL REFERENCES profile(id) ON DELETE SET NULL DEFERRABLE,
  event_type         text NOT NULL,
  from_status        text NULL,
  to_status          text NULL,
  generation         integer NOT NULL,
  reason             text NULL,
  source_revn        bigint NULL,
  target_revn        bigint NULL,
  base_revn          bigint NULL,
  preview_digest     text NULL,
  created_at         timestamptz NOT NULL DEFAULT now(),

  CONSTRAINT logos_branch_review_event__type_valid
    CHECK (event_type IN ('created', 'reviewer-assigned', 'reviewer-changed',
                          'changes-requested', 'resubmitted', 'approved',
                          'cancelled'))
);

CREATE INDEX logos_branch_review_event__review__idx
    ON logos_branch_review_event (review_id, created_at ASC, id ASC);
