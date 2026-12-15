# Team, Project, File and Page discovery

This is an analysis only. No dashboard, schema or product behavior changed.

## Existing model

| Product concept | Penpot source model | Relationship and enforcement |
|---|---|---|
| User | `profile` | Authentication identifies a profile; project/file access resolves through its memberships and permissions. |
| Workspace/team | `team` | `team_profile_rel` stores membership and role/permission data. Roles include owner, admin, editor and viewer (`common/src/app/common/types/team.cljc`). |
| Project | `project` | Each project has a `team-id`; per-profile access/pinning is represented through team/project profile relations (`common/src/app/common/types/project.cljc`, `backend/src/app/rpc/commands/projects.clj`). |
| Design file | `file` row | File metadata includes `project-id` and `team-id`; backend file commands apply authorization and persistence (`common/src/app/common/types/file.cljc`, `backend/src/app/rpc/commands/files*.clj`). |
| Page | Nested document data | File data contains an ordered `pages` vector and `pages-index`; page data contains the page id/name and object map (`common/src/app/common/types/file.cljc`, `common/src/app/common/types/page.cljc`). A Page is not a separate project folder. |

```mermaid
flowchart TD
  Profile -->|membership and role| Team
  Team -->|contains| Project
  Profile -->|project relation and pin state| Project
  Project -->|contains| File
  File -->|document data: ordered ids + index| Page
  Page -->|objects| Shape
```

Figma-like navigation can present Team → Projects → Files → Pages without
creating new persistence entities. “Drafts” and “Recent” should be projections
of existing personal/default-team, project, file and activity semantics; their
exact filter and permission behavior needs product acceptance before UI work.
Do not create a parallel local record store.

Backend/schema work is needed only for new ownership, sharing, grouping,
cross-team moves, ordering, or query semantics that existing relations cannot
represent. Risks include orphaning team/project relations, changing file
permission checks, and changing file/page document serialization. Acceptance
must cover existing personal/team projects, roles, invitations, project
membership, file moves, pages, shared files, migration compatibility and save,
reopen and export of old documents.
