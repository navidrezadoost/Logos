-- P0-013A: durable merge ledger for repeatable non-Main Branch merges.
--
-- The fork snapshot is fixed at branch creation and stops being a valid
-- merge base once a source branch has been merged into a target. This table
-- records every successful directed merge together with the durable source
-- checkpoint that the next merge of the same pair must use as its base.
--
-- Additive only: no existing table or column changes. A database without
-- merges keeps every native query result identical because the table is
-- empty.

CREATE TABLE logos_branch_merge (
  id                     uuid PRIMARY KEY,

  -- Lineage root shared by both branches.
  file_id                uuid NOT NULL REFERENCES file(id) ON DELETE CASCADE,

  -- Directed merge: source changes were applied onto target.
  source_branch_id       uuid NOT NULL REFERENCES logos_branch(id) ON DELETE CASCADE,
  target_branch_id       uuid NOT NULL REFERENCES logos_branch(id) ON DELETE CASCADE,
  source_file_id         uuid NOT NULL REFERENCES file(id) ON DELETE CASCADE,
  target_file_id         uuid NOT NULL REFERENCES file(id) ON DELETE CASCADE,

  -- Exact pre-merge revisions that were compared.
  source_revn            bigint NOT NULL,
  target_revn            bigint NOT NULL,
  base_revn              bigint NOT NULL,

  -- Which base the merge used: the original fork, or a prior merge
  -- checkpoint. `base_merge_id` points at the prior ledger row when the base
  -- came from an earlier merge of the same directed pair.
  base_kind              text NOT NULL,
  base_merge_id          uuid NULL REFERENCES logos_branch_merge(id) ON DELETE SET NULL,
  base_snapshot_id       uuid NULL,

  -- Durable checkpoint of the source state that was incorporated. It is a
  -- `file_change` row with `created_by = 'merge'` and no deletion date, so
  -- the native retention window never collects it.
  checkpoint_snapshot_id uuid NOT NULL,

  -- Resulting target revision after the merge.
  new_target_revn        bigint NOT NULL,

  -- Actor attribution. Survives profile purge as NULL.
  created_by             uuid NULL REFERENCES profile(id) ON DELETE SET NULL DEFERRABLE,
  created_at             timestamptz NOT NULL DEFAULT now(),

  CONSTRAINT logos_branch_merge__base_kind_valid
    CHECK (base_kind IN ('fork', 'merge')),
  CONSTRAINT logos_branch_merge__revns_valid
    CHECK (source_revn >= 0 AND target_revn >= 0 AND base_revn >= 0
           AND new_target_revn > target_revn),
  CONSTRAINT logos_branch_merge__distinct_branches
    CHECK (source_branch_id <> target_branch_id)
);

-- Latest merge of a directed pair drives the next merge base.
CREATE INDEX logos_branch_merge__pair__idx
    ON logos_branch_merge (file_id, source_branch_id, target_branch_id,
                           created_at DESC);

-- Reverse lookup for audit and lineage walks.
CREATE INDEX logos_branch_merge__target__idx
    ON logos_branch_merge (file_id, target_branch_id, created_at DESC);

CREATE INDEX logos_branch_merge__checkpoint__idx
    ON logos_branch_merge (checkpoint_snapshot_id);
