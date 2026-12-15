# Project information architecture

## Status: source baseline only

Penpot already has teams, projects, design files, and pages. The real
Dashboard and Workspace source is present in the pinned application. This
recovery did not add a second project model or change navigation.

The intended product path is:

`Workspace/Team → Projects → Design Files → Pages → Penpot Workspace`

The concepts “Drafts” and “Recent files” must map to supported Penpot
semantics. They must not create separate IndexedDB records or bypass team,
project, or file permissions. No navigation adaptation was made before R0.
