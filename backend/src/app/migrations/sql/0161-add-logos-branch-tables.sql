-- P0-012A: native File-scoped Logos Branch domain.
--
-- Branch scope is the File. Every primitive that carries a mutable head is
-- keyed by file id: file.revn, file_change, file_data, file_media_object and
-- file_profile_rel. An independent branch head therefore needs its own native
-- file row, created through the existing binfile copy path. Main keeps its
-- original file id and is represented by exactly one row whose branch id and
-- working file id both equal that file id.
--
-- Additive only: no column on team, project or file changes, and no existing
-- table is rewritten. A database without branches keeps every native query
-- result identical because the table is empty.

CREATE TABLE logos_branch (
  id                 uuid PRIMARY KEY,

  -- Lineage root. All branches of one native file share this id.
  file_id            uuid NOT NULL REFERENCES file(id) ON DELETE CASCADE,

  -- Native working file that owns this branch's revision stream. For Main it
  -- is the source file itself; for a branch it is the copied file row.
  branch_file_id     uuid NOT NULL REFERENCES file(id) ON DELETE CASCADE,

  name               text NOT NULL,
  is_main            boolean NOT NULL DEFAULT false,

  -- Immutable creator attribution. Survives profile purge as NULL.
  created_by         uuid NULL REFERENCES profile(id) ON DELETE SET NULL DEFERRABLE,

  -- Ancestry: the branch the source file belonged to. Main has no parent.
  source_branch_id   uuid NULL REFERENCES logos_branch(id) ON DELETE SET NULL DEFERRABLE,

  -- Source revision at creation. The branch content starts from this point.
  source_revn        bigint NOT NULL DEFAULT 0,

  -- Optional retained snapshot the branch was started from. Deliberately not
  -- a foreign key: file_change rows for revisions are collected after their
  -- retention window, and a snapshot is identified by its label, not by a
  -- durable row that a branch may pin.
  source_snapshot_id uuid NULL,

  status             text NOT NULL DEFAULT 'active',

  created_at         timestamptz NOT NULL DEFAULT now(),
  modified_at        timestamptz NOT NULL DEFAULT now(),

  CONSTRAINT logos_branch__name_not_blank
    CHECK (char_length(btrim(name)) > 0),
  CONSTRAINT logos_branch__name_size
    CHECK (char_length(name) <= 120),
  CONSTRAINT logos_branch__status_valid
    CHECK (status IN ('active', 'archived')),
  CONSTRAINT logos_branch__main_identity
    CHECK (NOT is_main OR
           (id = file_id AND branch_file_id = file_id AND name = 'main')),
  CONSTRAINT logos_branch__branch_file_distinct
    CHECK (is_main OR branch_file_id <> file_id)
);

-- Branch names are unique per source file, case-insensitively.
CREATE UNIQUE INDEX logos_branch__file_name__idx
    ON logos_branch (file_id, lower(name));

-- Exactly one Main row per source file.
CREATE UNIQUE INDEX logos_branch__one_main__idx
    ON logos_branch (file_id)
 WHERE is_main;

-- A native working file belongs to at most one branch.
CREATE UNIQUE INDEX logos_branch__branch_file__idx
    ON logos_branch (branch_file_id);

CREATE INDEX logos_branch__created_by__idx
    ON logos_branch (created_by);

CREATE INDEX logos_branch__source_branch__idx
    ON logos_branch (source_branch_id);
