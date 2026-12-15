# Remaining blockers — P0-006R-R1

1. **Host memory pressure:** 1.8 GiB available, 328 KiB swap free, active PSI,
   and an OOM record. Large existing Penpot/Java processes are in a separate
   environment and were left untouched. The owner can stop unneeded sessions
   from their terminals and recheck resources.
2. **Cache service:** no native Valkey or Redis server binary was found. Port
   6379 is occupied and cannot be safely reused for this task.
3. **Renderer build:** Emscripten and `/opt/emsdk/emsdk_env.sh` are missing;
   no compatible built renderer was found.
4. **Frontend dependencies:** the recovery checkout lacks `node_modules`.
   pnpm 12.16.1 is available offline, but dependencies were not installed
   while memory pressure remained active.
5. **Historical Logos source:** `Logos-main.zip` is unavailable on this host.
6. **No runtime evidence:** no services, frontend, browser workflow, asset
   audit, persistence check, or screenshot was produced.

PostgreSQL 18.6 executables are available, but no dedicated cluster was
started before the other service/build blockers were cleared.
