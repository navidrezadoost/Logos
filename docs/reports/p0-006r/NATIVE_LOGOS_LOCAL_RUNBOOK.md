# Native Logos local runbook

## Status: blocked; no verified start command

Repository: `$HOME/Documents/Github/Logos-Penpot-Native`  
Branch: `recovery/full-penpot-logos-native`  
Commit: `aa12e5208136804cbf8f80870bd4f36c69bee438`

This is a clean Penpot source clone. It has not been built or started. Do not
use Docker. Do not use port 4174 for the real application until browser
acceptance passes. Ports 4174 and 4175 were free at preflight; no process was
started on either port. The P0-006A prototype remains a separate repository.

The host did not meet runtime preflight: about 1.8 GiB RAM was available and
swap was exhausted. No isolated PostgreSQL or Valkey services were available;
existing instances were left untouched. The source pins pnpm 12.16.1, but
Corepack and pnpm are absent from PATH. `emcc` is also absent.

After resources and task-owned native services are available, record and
verify the exact dependency setup, database migration, backend command,
frontend watch command, renderer build, exporter setup, account bootstrap,
URLs, and shutdown steps here. No unverified command is presented as a
working runbook.
