-- P0-013C: durable execution outcome for an approved Main merge.
--
-- An approval is not a permanent permission token. When the approved merge
-- executes, the Review records who executed it, the exact Main revision it
-- produced and the durable merge-ledger row that carries the provenance.
-- The `merged` status is terminal: a second execution returns the recorded
-- result instead of writing again.
--
-- Additive only: existing rows keep NULL execution columns and every native
-- query result stays identical for a database without Main merges.

ALTER TABLE logos_branch_review
  ADD COLUMN merged_at       timestamptz NULL,
  ADD COLUMN merged_by       uuid NULL
    REFERENCES profile(id) ON DELETE SET NULL DEFERRABLE,
  ADD COLUMN merged_revn     bigint NULL,
  ADD COLUMN merged_merge_id uuid NULL
    REFERENCES logos_branch_merge(id) ON DELETE SET NULL;

ALTER TABLE logos_branch_review
  DROP CONSTRAINT logos_branch_review__status_valid;

ALTER TABLE logos_branch_review
  ADD CONSTRAINT logos_branch_review__status_valid
    CHECK (status IN ('open', 'changes-requested', 'approved',
                      'cancelled', 'merged'));

-- A merged Review must carry its execution provenance. `merged_merge_id` is
-- NULL only for a true no-change execution, which records no merge-ledger row
-- because there is nothing new to acknowledge.
ALTER TABLE logos_branch_review
  ADD CONSTRAINT logos_branch_review__merged_provenance
    CHECK (status <> 'merged'
           OR (merged_at IS NOT NULL
               AND merged_revn IS NOT NULL));

ALTER TABLE logos_branch_review_event
  DROP CONSTRAINT logos_branch_review_event__type_valid;

ALTER TABLE logos_branch_review_event
  ADD CONSTRAINT logos_branch_review_event__type_valid
    CHECK (event_type IN ('created', 'reviewer-assigned', 'reviewer-changed',
                          'changes-requested', 'resubmitted', 'approved',
                          'cancelled', 'merged'));

CREATE INDEX logos_branch_review__merged_merge__idx
    ON logos_branch_review (merged_merge_id)
 WHERE merged_merge_id IS NOT NULL;
