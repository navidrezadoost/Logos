# Real editor browser baseline

## Status: not run in this recovery

The browser baseline is not qualified. No backend or frontend was started, no
browser session was opened, and no new screenshots, traces, network logs, or
saved document evidence were captured.

The source inspection found the real Penpot authentication, dashboard,
workspace, rendering, and export modules in the pinned checkout. The supplied
task says the reference previously passed registration, login, project/file
creation, editor entry, editing, save/reopen, and PNG export. That prior result
is not a browser run performed by this recovery and is not used as a current
pass.

The required workflow remains unverified:

`Login → Dashboard → Project → File → Real Editor → Frame → Rectangle → Text
→ Edit → Save → Refresh → Reopen → Export`

Capture actual Penpot toolbar, layers, inspector, canvas, and style panels only
after a native R0 run passes. Do not use the P0-006A React screenshots as
evidence for the real editor.
