-- P0-018A-R2: retain the exact target state produced by content merges.
--
-- Existing rows stay NULL. A result snapshot is only recorded when the merge
-- transaction creates and persists the exact target content. Missing legacy
-- content is never inferred from the source checkpoint.

ALTER TABLE logos_branch_merge
  ADD COLUMN result_snapshot_id uuid NULL;

ALTER TABLE logos_branch_merge
  ADD CONSTRAINT logos_branch_merge__result_snapshot_fkey
    FOREIGN KEY (result_snapshot_id)
    REFERENCES file_change (id)
    ON DELETE NO ACTION
    DEFERRABLE INITIALLY DEFERRED,
  ADD CONSTRAINT logos_branch_merge__result_snapshot_kind
    CHECK (result_snapshot_id IS NULL OR kind = 'content');

CREATE UNIQUE INDEX logos_branch_merge__result_snapshot__idx
    ON logos_branch_merge (result_snapshot_id)
 WHERE result_snapshot_id IS NOT NULL;
