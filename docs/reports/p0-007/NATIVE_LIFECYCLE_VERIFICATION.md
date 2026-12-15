# Native lifecycle verification

The startup guide records task-owned launch commands and data paths for
PostgreSQL, Valkey, backend, exporter and Nginx. Their present processes and
loopback ports were verified. The exporter alone was restarted to apply and
verify its loopback listener; direct readiness returned HTTP 200 afterward.

The complete stack shutdown/restart procedure was not run. The genuine editor
remained available, and the audit did not establish that the user had no
unsaved edits. PostgreSQL, Valkey, backend and Nginx were not stopped. Their
shutdown ordering remains documented but is not yet proven by a lifecycle
exercise. After an agreed idle window, test the task-owned commands in
`docs/development/LOCAL_STARTUP_AND_SHUTDOWN.md`, then verify Dashboard,
Workspace and an existing file.

Status: startup currently running; full shutdown/restart verification deferred.
