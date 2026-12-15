-- P0-011B: one nullable scope discriminator on the native Penpot project.
-- Existing projects remain standalone. Never silently detach an organization
-- project on organization deletion; team_id and all existing IDs stay intact.
ALTER TABLE project
  ADD COLUMN organization_id uuid NULL
  REFERENCES logos_organization(id) ON DELETE RESTRICT;

CREATE INDEX project__organization_id__idx
  ON project(organization_id)
  WHERE organization_id IS NOT NULL;
