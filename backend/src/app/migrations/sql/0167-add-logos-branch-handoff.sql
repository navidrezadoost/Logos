-- P0-013D: Developer handoff bound to an approved design revision.
--
-- A handoff follows an approved Branch Review and precedes (when policy
-- requires it) the Main merge. It pins the exact revision the review approved
-- — generation, source revision, base snapshot and preview digest — so a later
-- branch change or resubmission makes the handoff stale rather than silently
-- retargeting it. A handoff grants no merge right; the merge command keeps its
-- own approval and conflict gates.
--
-- Additive only: a database without handoffs keeps every native query result
-- identical because the table stays empty.

CREATE TABLE logos_branch_handoff (
  id                 uuid PRIMARY KEY,

  review_id          uuid NOT NULL REFERENCES logos_branch_review(id) ON DELETE CASCADE,
  file_id            uuid NOT NULL REFERENCES file(id) ON DELETE CASCADE,
  source_branch_id   uuid NOT NULL REFERENCES logos_branch(id) ON DELETE CASCADE,

  -- Pinned revision context, copied from the approved review at creation.
  generation         integer NOT NULL,
  source_revn        bigint NOT NULL,
  base_snapshot_id   uuid NULL,
  preview_digest     text NOT NULL,

  -- Attribution. Survives profile purge as NULL.
  created_by         uuid NULL REFERENCES profile(id) ON DELETE SET NULL DEFERRABLE,
  developer_id       uuid NULL REFERENCES profile(id) ON DELETE SET NULL DEFERRABLE,

  spec               text NOT NULL,

  -- Asset/code/export verification. `verified` requires a reference; the
  -- default records that no artifact evidence has been attached yet.
  artifact_status    text NOT NULL DEFAULT 'not-verified',
  artifact_reference text NULL,

  status             text NOT NULL DEFAULT 'draft',
  acknowledged_at    timestamptz NULL,
  acknowledged_by    uuid NULL REFERENCES profile(id) ON DELETE SET NULL DEFERRABLE,

  created_at         timestamptz NOT NULL DEFAULT now(),
  modified_at        timestamptz NOT NULL DEFAULT now(),

  CONSTRAINT logos_branch_handoff__status_valid
    CHECK (status IN ('draft', 'requested', 'acknowledged',
                      'accepted', 'cancelled')),
  CONSTRAINT logos_branch_handoff__artifact_valid
    CHECK (artifact_status IN ('not-verified', 'verified', 'missing')),
  CONSTRAINT logos_branch_handoff__spec_not_blank
    CHECK (char_length(btrim(spec)) > 0),
  CONSTRAINT logos_branch_handoff__generation_positive
    CHECK (generation > 0),
  CONSTRAINT logos_branch_handoff__verified_needs_reference
    CHECK (artifact_status <> 'verified'
           OR (artifact_reference IS NOT NULL
               AND char_length(btrim(artifact_reference)) > 0))
);

CREATE INDEX logos_branch_handoff__review__idx
    ON logos_branch_handoff (review_id, created_at DESC);

CREATE INDEX logos_branch_handoff__developer__idx
    ON logos_branch_handoff (developer_id)
 WHERE developer_id IS NOT NULL;
