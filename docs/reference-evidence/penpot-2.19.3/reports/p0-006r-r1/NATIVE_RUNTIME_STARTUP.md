# Native runtime startup — P0-006R-R1

Status: **BLOCKED before service startup**.

The host had 1.8 GiB available RAM and 328 KiB free swap, with active memory
pressure and a same-day memory-cgroup OOM record. The recovery checkout has no
frontend `node_modules`. PostgreSQL 18.6 native tools exist, but no dedicated
cluster was created. No Valkey/Redis server executable was found, and port
6379 belongs to an existing service. Emscripten and compatible renderer
artifacts are also unavailable. Starting builds or services now would add
load without a complete route to the required runtime.

No service was started. No task-owned data directories, credentials, runtime
configuration, or logs were created. No database or cache was reused. No
Docker command was run.

When host resources are available and a compatible native cache binary is
provided, resume in this order and verify each step before continuing:

1. Create a fresh task-owned PostgreSQL 18.6 cluster and listen on loopback
   port 5433; apply only Penpot's pinned migrations.
2. Start a dedicated compatible cache/pub-sub process on loopback port 6380.
3. Start the pinned native Penpot backend against only those task-owned
   services.
4. Build genuine frontend assets and serve them on port 4175.
5. Build or verify the pinned renderer and exporter before testing those
   workflows.

Do not proceed while port 6379 is the only cache option. Keep service logs,
startup commands, process ownership, and before/after memory snapshots.
