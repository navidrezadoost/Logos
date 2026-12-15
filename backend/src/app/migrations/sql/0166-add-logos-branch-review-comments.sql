-- P0-013D: Bind design-review feedback to the reviewed revision.
--
-- A comment thread is the native feedback primitive: it is anchored to a page,
-- a point and an optional frame, so it already carries identifiable design
-- context. This migration lets a thread optionally record the Branch Review it
-- belongs to and the review submission generation it was raised against, so a
-- later resubmission can be told apart from the revision that was reviewed.
--
-- Additive only: both columns are nullable, so every existing comment query and
-- every comment created without a review keeps its current shape and behavior.

ALTER TABLE comment_thread
  ADD COLUMN review_id uuid NULL
    REFERENCES logos_branch_review(id) ON DELETE CASCADE,
  ADD COLUMN review_generation integer NULL;

CREATE INDEX comment_thread__review__idx
    ON comment_thread (review_id)
 WHERE review_id IS NOT NULL;
