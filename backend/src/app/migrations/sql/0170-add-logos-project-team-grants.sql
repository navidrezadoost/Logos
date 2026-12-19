-- LOGOS-AGENT-002-R1: explicit Team-to-Organization-Project grants.
-- This relation does not reuse team_project_profile_rel, which stores pins.
-- Rows are inert until the guarded Team-grant resolver is explicitly enabled.

ALTER TABLE project
  ADD CONSTRAINT project__id_organization_unique UNIQUE (id, organization_id);

CREATE TABLE logos_project_team_grant (
  id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  organization_id uuid NOT NULL REFERENCES logos_organization(id) ON DELETE RESTRICT,
  project_id      uuid NOT NULL,
  team_id         uuid NOT NULL REFERENCES team(id) ON DELETE RESTRICT,
  role            text NOT NULL,
  status          text NOT NULL DEFAULT 'active',
  created_by      uuid NULL REFERENCES profile(id) ON DELETE SET NULL,
  modified_by     uuid NULL REFERENCES profile(id) ON DELETE SET NULL,
  revoked_by      uuid NULL REFERENCES profile(id) ON DELETE SET NULL,
  created_at      timestamptz NOT NULL DEFAULT clock_timestamp(),
  modified_at     timestamptz NOT NULL DEFAULT clock_timestamp(),
  revoked_at      timestamptz NULL,

  CONSTRAINT logos_project_team_grant__project_scope_fkey
    FOREIGN KEY (project_id, organization_id)
    REFERENCES project(id, organization_id)
    ON DELETE CASCADE,
  CONSTRAINT logos_project_team_grant__role_valid
    CHECK (role IN ('head-of-design', 'ux-ui-designer', 'developer',
                    'ux-researcher', 'project-viewer')),
  CONSTRAINT logos_project_team_grant__status_valid
    CHECK (status IN ('active', 'suspended', 'revoked')),
  CONSTRAINT logos_project_team_grant__revocation_consistent
    CHECK ((status = 'revoked') = (revoked_at IS NOT NULL))
);

CREATE UNIQUE INDEX logos_project_team_grant__active_pair_idx
    ON logos_project_team_grant(project_id, team_id)
 WHERE status = 'active';

CREATE INDEX logos_project_team_grant__project_status_idx
    ON logos_project_team_grant(project_id, status, role);

CREATE INDEX logos_project_team_grant__team_status_idx
    ON logos_project_team_grant(team_id, status, project_id);
