# P0-008A Project organization audit

Date: 2026-11-21
Repository: `Logos-Penpot-Native`
Commit reviewed: `fd6960d8ce486243f5f2c4e9712d85f06157955a`
Runtime: `http://127.0.0.1:3449/`

## Scope and evidence

This audit reviewed the current frontend, RPC commands, authorization helpers,
shared entity schemas, and the database migrations that define the model. It
also opened the running application in Google Chrome 133 through Playwright.
The fresh browser had no session. It redirected to `?screen=auth-login`, loaded
the login form, and returned HTTP 200 from the environment and profile
endpoints. The screenshot is [login-current.png](evidence/login-current.png).

The authenticated Dashboard screenshot from the earlier native acceptance run
is [dashboard.png](../baseline-001/evidence/dashboard.png). That run verified
team/project/file navigation. The full Workspace and Frame, Rectangle, Text,
save/reload, and PNG export evidence is recorded in
[LOGOS_BASELINE_ACCEPTANCE.md](../LOGOS_BASELINE_ACCEPTANCE.md) and
[TEXT_PERSISTENCE_DIAGNOSIS.md](../p0-007/TEXT_PERSISTENCE_DIAGNOSIS.md).
This audit did not re-run authenticated mutations because this browser had no
logged-in session. No user data or credentials were read or changed.

## Current persisted model

| Concept | Frontend and RPC path | Persisted entity and access check |
|---|---|---|
| Profile | `app.main.data.profile`; session/profile loading in `app.main.ui` | `profile`; session identity resolves to a profile. |
| Team/workspace | `organization-team-switch*` in `ui/dashboard/organization_team_switch.cljs`; team list from `data/team.cljs` via `:get-teams`; member view in `ui/dashboard/team.cljs` | `team`; `team_profile_rel` stores team membership and role flags. `:get-teams`, member, invitation, create, update, and delete commands check the current profile's team or organization permissions. Invitations persist in `team_invitation`. |
| Project | `projects-section*` and `project-item*` in `ui/dashboard/projects.cljs`; project list via `:get-projects`; project menus in `ui/dashboard/project_menu.cljs` | `project.team_id`; `project_profile_rel` holds project-scoped permission rows. Team membership is also required for project permission rows to count. `team_project_profile_rel` stores the current profile's project pin. |
| Drafts | Sidebar item routes to the team's default project. The default project is displayed as “Drafts”; its menu cannot rename, move, duplicate, or delete it. | A `project` row with `is_default`; no separate Draft entity. It is team-scoped. It is not equivalent to Figma's private-per-user Drafts. |
| Design file | `files-section*`, `grid*`, and `file-menu-items*`; create/open/rename/delete/move/duplicate flow through dashboard data events and workspace navigation | `file.project_id` links the file to a project; `file_profile_rel` stores file-level permission/ownership flags. The owning team is resolved through the project. File RPCs check file/project/team permissions. |
| Page and shapes | Workspace page controls and `data/workspace/pages.cljs`; file data is loaded and saved by the Workspace persistence flow | Pages are in the file document data as ordered `pages` IDs plus `pages-index`; page objects contain shapes. There is no separate `page` table or dashboard Page entity. Current `file_data` storage holds file data fragments keyed by file and fragment IDs. |
| Share link | Workspace share-link UI in `ui/viewer/share_link.cljs`; `data/common.cljs` calls `:create-share-link` / `:delete-share-link` | `share_link` rows point to a file and carry page scope, comment/inspect policy, and owner. Creation checks file edit permission; deletion checks file edit permission and link owner/admin. Team invitations are a separate access path. |

Source anchors: `frontend/src/app/main/ui/dashboard.cljs`, `sidebar.cljs`,
`projects.cljs`, `files.cljs`, `project_menu.cljs`, `file_menu.cljs`,
`organization_team_switch.cljs`; `frontend/src/app/main/data/dashboard.cljs`,
`team.cljs`, `project.cljs`; `backend/src/app/rpc/commands/teams.clj`,
`projects.clj`, `files.clj`, `files_create.clj`, `files_share.clj`,
`management.clj`, `search.clj`; `common/src/app/common/types/{team,project,file,page}.cljc`;
`backend/src/app/migrations/sql/0002-add-profile-tables.sql`,
`0003-add-project-tables.sql`, `0028-add-team-project-profile-rel-table.sql`,
`0063-add-share-link-table.sql`, and `0141-add-file-data-table.sql`.

## Behavior inventory

| Behavior | Current UI and route | RPC and persisted entity | Finding |
|---|---|---|---|
| Team selection | Team/organization switcher at the top of the Dashboard sidebar. Team choice returns to that team's Dashboard overview. | `:get-teams`; `team` plus `team_profile_rel`; optional organization association. | Supported. The current team is route state, not a second project store. |
| Team membership | Members, invitations, settings and webhooks are Dashboard sections in `ui/dashboard/team.cljs`. Invite and role controls are permission-gated. | `:get-team-members`, invitation commands in `teams.clj` and `teams_invitations.clj`, team membership rows, invitation rows. | Supported. Owner/admin/editor/viewer permissions are enforced on the server. |
| Project creation and naming | `+ New project` on the team Projects view; project menu and inline rename. Create is hidden without edit permission. | `:create-project`, `:rename-project`; `project`, `project_profile_rel`. | Supported. New projects belong to one team. |
| Project deletion and recovery | Project menu asks for confirmation. Default/Drafts project is protected. Deleted content is exposed in the permission-gated Deleted section. | `:delete-project` sets logical deletion time; deletion worker handles retained data; restore/purge commands. | Supported as soft delete subject to the configured retention period. This is not an archive state. |
| Project movement and duplicate | Project menu offers duplicate and a move-to-team submenu when another team exists. | `:duplicate-project`, `:move-project`; project row and related file/team permissions. Both source and destination permissions are checked. | Supported. A move changes team scope and can change who can access the project and its files. |
| File creation and organization | Create in a project or Drafts. File cards and menus support open, rename, duplicate, delete and move; project grid also accepts file drag/drop. | `:create-file`, `:rename-file`, `:duplicate-file`, `:delete-file`, `:move-files`; file row and file data remain tied to the project. | Supported. Moving changes location and may change access; duplication creates a new file identity. |
| Dashboard navigation | Routes are under `/dashboard`: `recent`, `files`, `search`, `deleted`, `members`, `invitations`, `settings`, `libraries`, and `fonts`. Project files use the `files` screen plus `team-id` and `project-id` query params. | Route changes call the matching fetch commands; IDs are existing UUIDs. | Supported. `/dashboard/recent` is the team Projects overview, not a global recently-viewed page. |
| Recent files | Projects overview shows up to ten newest-modified files per project and a “show all files” action. | `:get-team-recent-files` orders by `file.modified_at`, partitions by project, limits each to ten. | Partly supported. There is no verified last-opened/recently-viewed feed. The route name “recent” can mislead. |
| Pinned/favorite items | Sidebar lists pinned projects only; pin appears in project card/header and project menu. | `:update-project-pin`; `team_project_profile_rel` is keyed by team, profile and project. | Project pinning is supported and per-profile. File favorites are not present in the audited schema/UI. |
| File ownership and sharing | Team member controls plus Workspace share-link panel. Shared libraries have their own file list. | `file_profile_rel`; `share_link`; `:create-share-link`, `:delete-share-link`; team invitation RPCs. | Supported mechanisms differ by scope. A share link has page-level scope and comment/inspect options; it is not project membership. |
| Move and duplicate actions | Same file/project menus support context-menu and overflow entry points; file move menu groups destinations by team/project. | `:move-files`, `:move-project`, `:duplicate-file`, `:duplicate-project`. | Supported; server authorization remains authoritative. There is no folder record. |
| Search and filtering | Sidebar search routes to a results page for the current team. Grid/list view is a persisted browser preference. | `:search-files` checks team read access and searches active file names in the current team; query excludes deleted content and only includes projects the SQL considers editable. | Supported but scoped and name-only. No verified cross-team or content search; results should not be described as global. |
| Deleted items | “Deleted” section is hidden for profiles without team edit permission; restore and permanent-delete controls are available. | `:get-team-deleted-files` includes files in a deleted project or individually deleted files; related restore/purge RPCs apply team edit checks. | Supported as trash/recovery. No separate archive entity or archived filter was found. |
| Pages within files | Page list and page operations are inside the Workspace, not Dashboard navigation. | Serialized in file document data (`pages`, `pages-index`, page objects); persistence uses the file document/save pipeline. | Supported; pages remain inside the existing file model. |
| Empty and loading states | Project/file grids have empty placeholders and create/import affordances. The team overview is rendered only when its project collection is present. A project with a positive count and missing file summaries passes a loading value to the grid. | Fetches: `:get-projects`, `:get-project-files`, `:get-team-recent-files`; no new records for empty states. | Supported with distinct viewer/editor and permission states. Validate exact copy and first-team onboarding in an authenticated session before changing them. |
| Permission-sensitive actions | Edit-only create, rename, move, delete and trash actions are hidden or disabled in UI. | RPCs enforce team, project and file checks. The backend returns not-found for many unauthorized reads to avoid leaking object existence. | UI state is a convenience; backend checks must remain intact. |

## Current Figma reference points

Figma's current help pages describe a file browser with teams, Recents, Starred,
Trash, and Drafts. Drafts are private to the user and each team has a Drafts
space. Starred files are user-specific and do not change file location. Figma
also announced a transition from projects to folders beginning August 3, 2026;
the rollout and folder depth differ by plan. Logos must not copy those meanings
by label alone.

References: [Figma guide to files and folders](https://help.figma.com/hc/en-us/articles/1500005554982-Guide-to-files-and-folders),
[updates to how drafts work](https://help.figma.com/hc/en-us/articles/18409526530967-Updates-to-how-drafts-work),
[guide to the file browser](https://help.figma.com/hc/en-us/articles/14381406380183-Guide-to-the-file-browser),
[star favorites](https://help.figma.com/hc/en-us/articles/360038511513-Star-your-favorite-files-and-folders),
[move a file](https://help.figma.com/hc/en-us/articles/360038511573-Move-a-file).

## Result

No product code changed. The candidate feature work that would add a global
viewed-Recents page or file favorites needs product decisions about scope,
privacy, and ordering, and cannot be validated in this unauthenticated browser
session. P0-008A therefore records a proposal instead of changing Dashboard
behavior. The existing authenticated Workspace and persistence evidence remains
valid from P0-007; no regression run was possible in this session.
