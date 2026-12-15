# First Organization vertical slice: implementation specification

Status: implemented under P0-010B1 and verified against an isolated restore.
The live database and runtime were not migrated, and the feature flag ships off.
The as-built record, evidence and remaining rollout prerequisites are in
`docs/reports/p0-010/P0-010B1-ORGANIZATION-SLICE-IMPLEMENTATION.md`. The product
rules in `LOGOS_PRODUCT_DECISION_LEDGER.md` govern this design, and the design
below is still the agreed shape; the notes that follow record where the build
matches it.

## Outcome and scope

An authenticated user creates an Organization, becomes its Owner in the same
transaction, sees it in the genuine Dashboard, and sees it again after reload.
This slice does not create or move Projects, invite members, add Teams, change
the legacy `project.team_id`, alter file IDs, or implement the future resolver.
Existing Penpot Team and Project records and their access paths remain intact.

## Data and transaction

Add `logos_organization` with UUID primary key, nonempty name, nullable
description, nullable logo storage reference, creator profile FK and timestamps.
Add `logos_organization_member` with organization/profile FKs, a server-owned
role key and unique `(organization_id, profile_id)`. Restrict deletion of
referenced profiles and organizations pending a retention design. Create the
organization and its creator's active `organization-owner` membership in one
database transaction. Only the server assigns the owner key; reject caller role
or permission fields. No backfill, modification of legacy rows, or project
association is needed for this slice. Enforce field limits in server schemas
and database constraints; choose exact limits during implementation review.

## API, authorization and validation

Proposed authenticated RPCs: `create-logos-organization` takes name, optional
description and optional previously authorized logo reference; it returns the
new organization summary. `get-logos-organizations` lists organizations for
which the current profile has an active direct membership. Resolve the actor
from the server session, never a client-provided creator or role. Reject blank
or oversized names, oversized descriptions, unknown fields and invalid or
unauthorized logo references. Read/write operations fail closed when the feature
flag is off. Governance grants no project content access. Rate limits, logging
and errors follow existing RPC conventions; avoid logging descriptions or tokens.

Logo handling is optional: first release may create with no logo. A future
upload path must use the existing authorized storage pipeline, validate type
and size, and associate only a file owned or explicitly usable by the actor.
Do not accept arbitrary URLs or storage IDs as proof of access. If upload is
not delivered in the first slice, expose no nonfunctional upload control and
document that limitation in acceptance.

## Dashboard and flag

Add an Organization entry and create form to the existing Dashboard router
and components, behind a server-owned feature flag disabled by default and
enabled for development. The backend enforces the same flag independently of
UI visibility. Provide loading, empty, validation, retryable error and success
states; prevent duplicate submission and show the returned persisted record.
Reload and navigation must fetch the server list rather than relying on local
state. Preserve existing Dashboard, Drafts, Workspace and keyboard navigation.

## Required acceptance and rollback

- Integration tests: atomic create/owner assignment including rollback on
  failure; validation; authenticated list isolation; denied unauthenticated
  calls; flag-off denial; rejected forged owner/permission/logo inputs; legacy
  Project and Team behavior remains unchanged.
- Authenticated Chromium: enable the flag, create a uniquely named disposable
  organization, observe success, reload, and verify the same ID and fields;
  exercise empty, loading, error and keyboard states. Test a second user cannot
  list it. Repeat the current Workspace save/reopen/export baseline.
- Before migration, take and verify a restorable database and object-storage
  backup; review SQL, test on a restored copy, record schema and row counts,
  and rehearse recovery. Apply additive migration with flag off. Roll back
  application behavior by disabling the flag first; keep new tables and data
  until an approved recovery decision. A destructive schema rollback requires
  an explicit data retention and restore plan, never an automatic drop.
- Gate release on server authorization, E2E, existing regression and backup
  evidence. No migration should run in the present iteration.
- The backup gate is satisfied by P0-010A: see
  `docs/reports/p0-010/P0-010A-DATA_RECOVERY_QUALIFICATION.md` for the verified
  recovery point and the isolated restore result.
- Place the additive migration at
  `backend/src/app/migrations/sql/0159-*.sql` (0159 is the next free number)
  and register it in order in the `migrations` vector of
  `backend/src/app/migrations.clj`; the applied ledger step name must equal the
  registry `:name`.
