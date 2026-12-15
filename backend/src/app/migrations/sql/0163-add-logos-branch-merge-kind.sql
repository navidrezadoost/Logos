-- P0-013A-R1: distinguish content merges from no-op integration cursor rows.
--
-- A merge whose source changes are already identical on the target applies no
-- content, yet the source state still has to be acknowledged so the next
-- merge of the pair uses it as its base. Such a row records the source
-- checkpoint with `kind = 'no-op'` and leaves the target revision unchanged.
--
-- Additive only: existing rows default to `kind = 'content'` and continue to
-- satisfy `new_target_revn > target_revn`.

ALTER TABLE logos_branch_merge
  ADD COLUMN kind text NOT NULL DEFAULT 'content';

ALTER TABLE logos_branch_merge
  ADD CONSTRAINT logos_branch_merge__kind_valid
    CHECK (kind IN ('content', 'no-op'));

ALTER TABLE logos_branch_merge
  DROP CONSTRAINT logos_branch_merge__revns_valid;

-- A content merge advances the target revision. A no-op acknowledgement keeps
-- the target revision and only moves the integration cursor.
ALTER TABLE logos_branch_merge
  ADD CONSTRAINT logos_branch_merge__revns_valid
    CHECK (source_revn >= 0 AND target_revn >= 0 AND base_revn >= 0
           AND ((kind = 'content' AND new_target_revn > target_revn)
                OR (kind = 'no-op' AND new_target_revn = target_revn)));
