-- Logos Organization first vertical slice (P0-010B1).
--
-- Additive only: two new tables, no change to team, project, file, or any
-- existing relation table. `project.team_id`, `team_profile_rel`,
-- `project_profile_rel`, `file_profile_rel` and the permission resolver are
-- untouched. No Organization-to-Project link exists in this slice.
--
-- Ownership lives in logos_organization_member: exactly one active row with
-- role 'organization-owner' per organization is allowed (partial unique
-- index). Creation inserts the organization and its owner membership in one
-- transaction, so an ownerless organization cannot be committed through the
-- supported path.

CREATE TABLE logos_organization (
  id           uuid PRIMARY KEY DEFAULT gen_random_uuid(),

  name         text NOT NULL,
  description  text NULL,

  -- Optional logo/avatar reference into the authorized storage pipeline.
  -- Nullable, and no code path in this slice sets it: the upload control is
  -- deferred. An arbitrary path or URL can never be stored here (uuid FK).
  logo_id      uuid NULL REFERENCES storage_object(id) ON DELETE SET NULL DEFERRABLE,

  -- Creator attribution. Kept nullable and SET NULL so that purging a profile
  -- stays possible; the organization and its ownership survive the purge.
  created_by   uuid NULL REFERENCES profile(id) ON DELETE SET NULL DEFERRABLE,

  status       text NOT NULL DEFAULT 'active',

  created_at   timestamptz NOT NULL DEFAULT now(),
  modified_at  timestamptz NOT NULL DEFAULT now(),

  CONSTRAINT logos_organization__name_not_blank
    CHECK (char_length(btrim(name)) > 0),
  CONSTRAINT logos_organization__name_size
    CHECK (char_length(name) <= 160),
  CONSTRAINT logos_organization__description_size
    CHECK (description IS NULL OR char_length(description) <= 2000),
  CONSTRAINT logos_organization__status_valid
    CHECK (status IN ('active', 'disabled', 'archived'))
);

CREATE INDEX logos_organization__created_by__idx
    ON logos_organization(created_by);

CREATE TABLE logos_organization_member (
  id                uuid PRIMARY KEY DEFAULT gen_random_uuid(),

  organization_id   uuid NOT NULL REFERENCES logos_organization(id) ON DELETE CASCADE,
  profile_id        uuid NOT NULL REFERENCES profile(id) ON DELETE CASCADE,

  -- Static, server-owned role key. Clients cannot send a value here.
  role              text NOT NULL,
  membership_status text NOT NULL DEFAULT 'active',

  created_at        timestamptz NOT NULL DEFAULT now(),
  modified_at       timestamptz NOT NULL DEFAULT now(),

  CONSTRAINT logos_organization_member__pair_unique
    UNIQUE (organization_id, profile_id),
  CONSTRAINT logos_organization_member__role_valid
    CHECK (role IN ('organization-owner', 'organization-admin', 'organization-member')),
  CONSTRAINT logos_organization_member__status_valid
    CHECK (membership_status IN ('active', 'disabled', 'removed'))
);

-- Leftmost organization_id lookups are served by the UNIQUE btree above.
CREATE INDEX logos_organization_member__profile_id__idx
    ON logos_organization_member(profile_id);

-- At most one active owner per organization. Ownership transfer stays
-- possible: demote the current owner (or flip its status) and insert the new
-- one in the same transaction; only a single-statement swap would collide.
CREATE UNIQUE INDEX logos_organization_member__active_owner__idx
    ON logos_organization_member(organization_id)
 WHERE role = 'organization-owner'
   AND membership_status = 'active';
