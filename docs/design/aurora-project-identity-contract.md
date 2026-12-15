# Aurora Project Identity and File Explorer Contract

## Status

Architecture review for R1-D1D2A. This document records the current data and
component boundaries. It does not approve a schema change or implement the
project-card redesign.

**Repository base:** `e8f224bcbc7128a4bbc509b7be14d7d9a2a02da2`
**Branch:** `logos/ui-aurora-r1d1d2-project-identity`

## Summary

The current project API supports project names, timestamps, default status,
team identity, the signed-in user's pin state, and file counts. Recent-file
records also expose real thumbnails. The project model has no description or
cover field.

Profile photos and team membership exist. The current APIs do not define a
project-contributor list. Team members inherit team-level access, so showing
them as project participants would make an unsupported claim. Project and
file access relations exist, but they are not a product contract for project
contributors.

The file explorer can use the existing file records and thumbnails. It must
remain a flat project view. No folder model or file-data change is needed.

## Current data inventory

| Requested value | Current source | Classification | Safe use |
|---|---|---|---|
| Project name | `project.name`, returned by `get-projects` | A — persistent | Display and rename through the existing project flow. |
| Project description | No project schema field or API result | D — needs persistence and API support | Omit until an approved nullable description field and update/read contract exist. |
| Custom project cover | No project cover field or API result | D — needs persistence and API support | Do not upload or store a custom cover in this phase. |
| Preview derived from a project file | `get-team-recent-files` returns up to ten recent files per project, including `thumbnail-id` | C — presentation-only derivation | Use an existing recent-file thumbnail as a labeled visual preview; do not call it a custom project cover. |
| Profile photo | Profile `photo-id` / resolved `photo-url`; shared avatar component supports photo and generated initials | A — persistent profile data | Reuse only for people whose relationship to the card is established. |
| Team membership | `team_profile_rel`; `get-team-members` returns profile and photo fields | B — existing relationship | May show in a clearly labeled team-members area. Do not label team members as project contributors. |
| Project-level access | `project_profile_rel` stores per-profile project permission rows | B — existing access relationship, not a contributor contract | Do not infer collaboration or activity from permission rows. Current project APIs do not return a project participant list. |
| User pin state | `team_project_profile_rel.is_pinned`, selected for the current profile | A — persistent | Preserve the existing pin control and state. |
| File count | `get-projects` computes active `count` and `total-count` | A — derived by API | Preserve the active-file count and current deleted-file behavior. |
| File preview and metadata | `get-project-files` returns file name, modified time, revision, sharing state, and `thumbnail-id` | A — persistent file data | Keep actual document thumbnails, file names, modified times, sharing state, and existing file actions. |

### Source evidence

- `common/src/app/common/types/project.cljc`: project schema fields are `id`,
  timestamps, `name`, `is-default`, `is-pinned`, `count`, `total-count`, and
  `team-id`.
- `backend/src/app/rpc/commands/projects.clj`: `get-projects` selects `p.*`,
  the current user's pin state, active file count, and total file count.
- `backend/src/app/migrations/sql/0003-add-project-tables.sql`: the project
  table has no description or cover column. `project_profile_rel` stores
  permission roles and timestamps.
- `backend/src/app/migrations/sql/0028-add-team-project-profile-rel-table.sql`:
  the relation stores per-user project pin state.
- `backend/src/app/rpc/commands/files.clj`: `get-team-recent-files` returns
  the ten newest files per project and their thumbnail IDs;
  `get-project-files` returns the project file list with thumbnail IDs.
- `backend/src/app/rpc/commands/teams.clj`: `get-team-members` returns team
  profile/photo data. `get-team-users` combines team, project, and file access
  records; it is not a project-specific contributor endpoint.
- `frontend/src/app/main/ui/ds/product/avatar.cljs`: the shared avatar handles
  profile photos and generated initials.
- `frontend/src/app/main/ui/dashboard/projects.cljs`: project cards render
  name, active file count, modified time, pin/create/options actions, and a
  recent-file strip. The recent-file collection is grouped by `project-id`
  and sorted by `modified-at` for each card.
- `frontend/src/app/main/ui/dashboard/grid.cljs`: existing file cards render
  real thumbnails, file names, metadata, selection, and file menu actions.
- `frontend/src/app/main/refs.cljs`: `refs/projects`, `refs/project`, and
  `refs/files` derive the project and file maps from frontend state. The
  Dashboard's recent-file ref is derived from the `:recent-files` state map.

### Authenticated runtime API check

Read-only calls to the running native app returned HTTP 200. The project
response contained `id`, `team-id`, `name`, `created-at`, `modified-at`,
`deleted-at`, `is-default`, `is-pinned`, `count`, and `total-count`. It did not
contain description, cover, or participant fields. The recent-file response
contained `id`, `project-id`, `team-id`, `name`, `created-at`, `modified-at`,
`revn`, `vern`, `is-shared`, `thumbnail-id`, and `row-num`. Only field names
were recorded; project names, identifiers, and other account data were not
copied into this report.

## Project-card hierarchy

Use the supplied visual as a layout reference, not as a source of project
data:

1. **Preview area:** show the newest available real file thumbnail as a
   project preview. It remains a file preview, not a custom cover. If no
   thumbnail is available, show a neutral branded fallback with no invented
   image or project-specific claim.
2. **Identity row:** show the project name and the existing options action.
   Keep the heading and menu keyboard accessible.
3. **Description:** do not render sample or generated descriptions. Reserve
   this row for a later approved persistent field; omit it when unavailable.
4. **People:** do not show team avatars as project collaborators. If a future
   requirement asks for team membership, label that group as team members and
   use the existing avatar component. A project-contributor group needs a
   precise source and semantics first.
5. **Footer:** show the existing active-file count and preserve pin, create,
   and options actions. Keep Drafts behavior and project navigation intact.

At narrow widths, the preview and identity must remain within the card bounds;
actions must not overlap text. At wide widths, retain the responsive card
columns and spacing already established by the Aurora project-card work.

## Data boundaries and possible persistence work

### Description

A description needs a nullable project field, a compatible migration, and
read/update API support with existing project permission checks. The frontend
must trim and constrain edits consistently with the backend schema. Old
projects need to remain valid with no description.

### Custom cover

A custom cover needs a project reference to a stored media object, an upload
and replacement flow, permission checks, and cleanup behavior when a cover is
replaced or a project is deleted. Reuse the existing storage service only
after reviewing its object ownership and garbage-collection rules. A recent
file thumbnail can provide a no-migration preview in the meantime.

### Participants

First define whether the label means project access, explicit project grants,
or active collaborators. These are different sets. Team membership grants
access to team projects, while project and file relations are permission
records; neither proves that a person contributed to the project. A
contributor feature needs an explicit source and a permission-filtered API.
Do not add a new association until the product definition requires one.

No backend code, schema, or migration changes are part of R1-D1D2A.

## File explorer contract

The project Files view remains one flat collection. Improve the visual rhythm
of the existing responsive grid while preserving its current grid/list toggle
and preference, actual thumbnail rendering, file names, modified-time display,
sharing markers, menus, selection, multi-selection, keyboard operation,
drag/drop, import, and navigation.

The supplied directory-style image does not authorize folders. Do not add
folder labels as stored data, path semantics, or nested routes. If a file has
no thumbnail, keep the existing placeholder/thumbnail-generation behavior.
If a thumbnail request fails, keep the file usable and show the fallback.

## Component ownership

| Area | Existing owner | Proposed responsibility |
|---|---|---|
| Project list, project actions, recent-file grouping | `app.main.ui.dashboard.projects` | Compose card regions from project and recent-file data; preserve project actions and routes. |
| Project files and file-grid interaction | `app.main.ui.dashboard.grid` | Keep file-card behavior and improve only its presentation/layout. |
| Project/file fetch and dashboard state | `app.main.data.dashboard`, `app.main.data.project` | No state-model changes for the presentation-only phases. |
| Project data and permission APIs | `app.rpc.commands.projects` | No changes in this architecture gate. Any new persistent fields need a separately approved API/schema phase. |
| Profile avatars | `app.main.ui.ds.product.avatar` | Reuse only with verified identity semantics. |

## Accessibility and behavior requirements

- Keep headings semantic and preserve accessible names for project and file
  actions.
- Make project navigation reachable by keyboard; do not make the whole card
  intercept pin, create, or menu controls.
- Keep visible focus indication and selected/multi-selected file states.
- Use empty, missing-thumbnail, and loading states that do not imply data
  exists when it does not.
- Keep text readable at narrow widths and allow long project/file names to
  wrap or truncate without hiding actions.
- Preserve Drafts protections, pin state, project rename, file count,
  thumbnail behavior, file selection, drag/drop, and grid/list preference.

## Phased implementation plan

1. **R1-D1D2A — Architecture review:** this document; no product code or
   persistence change.
2. **R1-D1D2B — Project identity presentation:** use real recent-file
   thumbnails and neutral fallbacks. Omit description and contributor fields
   until their data contracts are approved. Preserve existing actions.
3. **R1-D1D2C — File explorer presentation:** refine the existing flat grid
   and interaction states without changing file records or route semantics.
4. **Separate data-contract approval, if needed:** define and approve
   description, custom-cover, or contributor semantics before any backend
   schema/API implementation.

## Regression acceptance matrix

| Area | Required check |
|---|---|
| Project data | Existing projects render from current API fields; no fabricated descriptions, covers, or participants appear. |
| Preview | Existing thumbnail is used when available; neutral fallback appears when absent; file itself still opens normally. |
| Actions | Pin, create, options, rename, project navigation, and Drafts behavior remain correct. |
| Responsive layout | Cards remain readable and contained at narrow and wide viewports; actions do not overlap. |
| File explorer | Existing thumbnails and metadata remain; grid/list preference, selection, multi-selection, keyboard, drag/drop, menus, and import continue to work. |
| Persistence boundary | No project/file schema or backend API changes occur in presentation-only phases. |
| Regression | Authenticated Dashboard and Workspace acceptance, save/reload, and export remain passing after implementation. |

## Review decision

The screenshots are illustrative. The supported frontend-only first step is
to derive a visual preview from an existing recent-file thumbnail and improve
the flat file grid. Descriptions, custom covers, and project-contributor
avatars are not available as a complete project identity contract today.
R1-D1D2A is complete at the architecture level; implementation should begin
only in the separately scoped presentation phases.
