# Logos project organization: product specification

Status: P0-008B breadcrumb implemented; authenticated acceptance is pending.

Source baseline: Penpot 2.19.3 at commit
`fd6960d8ce486243f5f2c4e9712d85f06157955a`.

## Confirmed model and product rules

Logos uses the existing Penpot hierarchy:

```text
Profile
└── Team / Workspace
    └── Project
        └── Design File
            └── Pages
                └── Shapes
```

A team's `Drafts` entry is its protected default project. It is team-scoped in
the current data model and must not be described as private to one profile.
Projects group design files. Pages belong to a file document. Project pins are
per-profile; file favorites do not exist in the audited model. Moves can change
access because team and project membership determine permissions.

The Dashboard must keep the existing IDs and authorization paths. Do not add a
folder table, duplicate file records for presentation, or treat a project pin
as a file favorite.

## Recommended navigation hierarchy

This proposal uses existing concepts only:

```text
Team / Workspace switcher
├── Search                           current team; file names
├── Projects                         team overview
├── Drafts                           team's default project
├── Sources
│   ├── Libraries
│   └── Fonts
├── Pinned projects                  current user's project pins
└── Deleted                          permission-gated recovery

Projects → Project → Design File → Pages
```

The current sidebar already contains these sections. Keep the team switcher at
the top, followed by Search, Projects and Drafts, then Sources and Pinned
Projects; keep Deleted where the current permission-aware Dashboard exposes
it. The team overview remains the project list. A project view lists its files.
A file opens the genuine Workspace, where the page list stays inside the file.

Do not add a global `Recent` item until the product owner defines whether it
means last opened, last edited, or both, and whether it spans one team or every
team. The current `recent` route is a Projects overview and its file previews
are ordered by modification time. Do not add file `Starred` until the owner
defines privacy and sharing semantics.

## Interaction specification

### Team and project navigation

- The team/workspace switcher lists teams the profile can access. Selecting a
  team opens that team's Projects overview.
- Projects are sorted by project modification time. Each project row/card
  shows its name, active file count, recent modified file previews, and a
  `Show all files` action when applicable.
- Selecting a project opens that project's file listing. Keep the current
  team/project IDs in the route.
- The project file listing header shows a keyboard-accessible `Projects /
  Project name` breadcrumb. `Projects` returns to the active team's overview.
  The project name remains the current location. This adds no storage or
  permission rule. Authenticated browser acceptance remains pending.
- Drafts opens the team's protected default project. Do not offer rename,
  move, duplicate or delete on this project.

### Project and file actions

- Show create, rename, move, duplicate and delete actions only where current
  permissions allow them. Keep backend checks authoritative.
- New project creates one project in the active team.
- New file creates one design file in the active project. Drafts creates a
  file in the default project.
- Project and file menus keep the same actions whether opened by keyboard,
  pointer context menu, or overflow control.
- Moving a project or file must name the destination team and project. If the
  move crosses teams, keep a clear confirmation of the access change before
  mutation; the current permission and confirmation behavior must be reviewed
  in a real session before any redesign.
- Duplicate creates a new identity. It must not be presented as move or rename.
- Delete is recoverable while Penpot's retention policy allows it. Use the
  current `Deleted` label until the owner defines a separate archive feature.

### Search and file listing

- Search is scoped to the selected team and searches file names. The UI must
  keep that scope visible and avoid implying document-content search.
- Grid/list preference applies to existing project/file listings. Preserve
  keyboard access and file actions in both views.
- A project lists its files. A project overview may show recent modified files,
  but must label them as modified/recent previews until a viewed-Recents model
  is approved.

### Empty, loading, and error states

- Keep the current create/import affordance in empty editable projects and
  files. Viewer-only empty states must not imply the user can create.
- Keep loading states distinct from empty states while project/file summaries
  load.
- Use the global Penpot error and permission handling. Do not show an empty
  state for a failed RPC.
- Confirm first-team and no-project copy in an authenticated browser session
  before changing it.

### Permission behavior

- Hiding an action in the frontend does not grant access. Team, project, file,
  and share-link RPC checks continue to decide access.
- Deleted-item actions remain limited to eligible team roles.
- Share links remain file-scoped, page-scoped, and governed by their current
  comment/inspect settings. Team invitations remain separate.

### Responsive and accessible behavior

- Preserve the current collapsible/scrollable sidebar and grid/list layouts.
- Every navigation target and menu action must work with keyboard focus and
  Enter/Space where appropriate; the proposed breadcrumb must be a semantic
  link with visible focus.
- Menus must remain within the viewport at narrow widths. Do not encode access
  actions only in hover states.
- Exact mobile breakpoints and compact-sidebar behavior are not yet product
  requirements. Record them as open decisions before a responsive redesign.

## Figma comparison boundary

Figma's current help pages describe team-specific private Drafts, user-specific
Starred files/folders, Recents, Trash, and a transition from projects to folders
that started August 3, 2026. Logos can use familiar navigation patterns, but
must keep Penpot's team-scoped default project, project pins, flat projects,
file permissions and page model unless the owner approves a compatible design.

References: [files and folders](https://help.figma.com/hc/en-us/articles/1500005554982-Guide-to-files-and-folders),
[drafts changes](https://help.figma.com/hc/en-us/articles/18409526530967-Updates-to-how-drafts-work),
[file browser](https://help.figma.com/hc/en-us/articles/14381406380183-Guide-to-the-file-browser),
[Starred](https://help.figma.com/hc/en-us/articles/360038511513-Star-your-favorite-files-and-folders).

## Open product decisions

1. Does Logos need a global viewed-Recents page? If yes, define event source,
   team/account scope, ordering, and how inaccessible/deleted files appear.
2. Does Logos need file favorites? If yes, define privacy, cross-device
   persistence, ordering, team scope, and whether the list can expose files
   whose permissions later change.
3. Should projects remain flat, or should users be able to nest projects?
   Keep the current flat model until the owner decides; nested groups would
   affect schema, APIs, moves, permissions, migration and URLs.
4. What does “archive” mean separately from current recoverable deletion?
5. Which viewport widths and sidebar states are supported for mobile/tablet?

## Prioritized backlog

| Priority | Work | Dependency | Acceptance | Rollback |
|---|---|---|---|---|
| P0-008B | Add a visible `Projects / Project` breadcrumb to the project file listing. | Implemented; authenticated Chromium acceptance is pending. | Breadcrumb returns to the active team's Projects overview by keyboard and pointer; file creation/opening and permissions remain unchanged. | Revert the focused frontend component/style changes; no data migration. |
| P0-008C | Decide whether Recents and file favorites are product requirements. | Owner answers open decisions 1–2. | Written semantics, privacy, ordering and access rules. | No product code until decision. |
| P0-008D | Assess project nesting and archive semantics only if requested. | Owner answers open decisions 3–4. | Model/API/migration proposal and compatibility review before coding. | No schema or data change during discovery. |
| P0-008E | Set responsive Dashboard acceptance widths. | Owner answers open decision 5. | Screenshot and keyboard acceptance at each agreed width. | Revert UI-only layout changes independently. |
