# Project organization model and change impact

Reviewed at commit `fd6960d8ce486243f5f2c4e9712d85f06157955a`.

## Existing relationships

```mermaid
flowchart TD
    P[Profile] -->|team_profile_rel: membership and role| T[Team / Workspace]
    T -->|team_id| PR[Project]
    P -->|project_profile_rel: project access| PR
    P -->|team_project_profile_rel: pin state| PR
    PR -->|project_id| F[Design file]
    P -->|file_profile_rel: file access| F
    F --> FD[file_data fragments]
    FD --> PG[Pages in file document]
    PG --> SH[Shapes in page objects]
    F --> SL[share_link: scoped access]
```

`PROFILE`, `TEAM`, `PROJECT`, and `FILE` have database identities. A project
belongs to one team. A file belongs to one project. A file's team is resolved
through that project. Role and permission relations are profile-scoped and
must remain tied to current team membership. A default project represents
Drafts; it is not a separate entity. Pin state is profile/project scoped.

Pages and shapes live in the serialized file document. The shared file schema
uses ordered `pages` IDs and a `pages-index`; each page contains its shape
objects. Current `file_data` rows persist document fragments. There is no
standalone page table.

## Capability classification

Categories follow the P0-008A brief: (1) already supported in Penpot; (2)
backend-supported but missing or awkward in UI; (3) frontend presentation
change; (4) compatible backend extension; (5) schema/data migration; (6)
product-owner decision required.

| Capability | Class | Evidence and impact |
|---|---:|---|
| Team/workspace switcher and membership | 1 | `:get-teams`, membership, member and invitation commands exist. Keep team IDs and role checks. |
| Projects under teams; create, rename, duplicate, move and recoverable delete | 1 | `project` row, relation tables, existing commands and menus cover these operations. No parallel project store. |
| Default project labeled Drafts | 1 | Existing protected `project.is_default` behavior. It is team-scoped and does not match Figma private Drafts semantics. |
| Project pins | 1 | `team_project_profile_rel` stores per-profile project pin state. This is not file favorites. |
| File create, rename, duplicate, move, delete/recover | 1 | Existing file RPCs and dashboard menus; backend checks source/destination permissions. |
| File share links | 1 | `share_link` stores file, page scope, comment/inspect settings and owner. Team invitations are separate. |
| Pages inside a file | 1 | Existing document schema and workspace page operations; no new table is needed for dashboard grouping. |
| Visible project breadcrumb | 3 | Can route to existing team overview with existing IDs; no schema or RPC required. Candidate for P0-008B after approval and browser session. |
| Better explanation of current per-project modified-file previews | 3 | Existing data already includes file/project modification times; a label or help text can clarify semantics without data changes. |
| Global viewed-Recents feed | 4 or 5 | Current feed is per-team, per-project and ordered by file modification time. Viewed time and account/team scope need an event/read model; storage choice may need schema work. |
| File favorites / Starred | 5 | No file-favorite relation or persisted flag found. Must define per-user privacy and persistence; do not overload project pin state. |
| Search across teams or document content | 4 | Current query is team-scoped and name-only. Expand API/query scope and preserve permission filtering. Full-text indexing may be needed if content search is requested. |
| Nested projects/folders | 5 | Current `project.team_id` is a flat team-to-project relationship. Nesting needs parent relation, recursive permissions/moves, route/UI and migration rules. |
| Archive distinct from Deleted | 6 | No archive state found. Define difference, visibility, retention, restore and permission rules first. |
| Draft privacy different from current default project | 6 | Current Drafts are a team default project. Decide whether private per-user drafts are required; this affects ownership and access, not just label. |
| Mobile breakpoints and compact navigation | 6 | Current grid/list and scrollable sidebar exist, but no Logos-specific viewport acceptance was supplied. |

## Permission and compatibility risks

- Team roles normalize owner/admin/editor/viewer; owner and admin imply edit,
  and a team membership grants read. Project and file permission rows only
  count with a live team membership.
- Project/file mutations must keep the current permission helper paths. Move
  operations check edit rights on source and destination; cross-team moves can
  change access.
- Logical deletion is used for project and file recovery. Do not replace it
  with destructive delete or an invented archive flag.
- Keep existing team, project, file, page and shape IDs. A visual grouping must
  not duplicate file records or change old file serialization.
- Do not add schema until a product decision names the behavior and an
  authorization, migration, and backward-compatibility design has review.

## Recommended implementation order

1. If approved, implement the UI-only project breadcrumb and validate it in an
   authenticated Chromium session. Rollback is a component/style revert.
2. Resolve Recents and file-favorite product questions before designing any
   new persistence or RPC path.
3. Only then assess nesting, archive, or private Drafts as explicit model
   changes with migration and permission plans.

No code, schema, migration, or authentication change was made in P0-008A.
