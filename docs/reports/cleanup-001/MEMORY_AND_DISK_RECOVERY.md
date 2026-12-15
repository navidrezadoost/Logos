# Memory and disk recovery

Measurements captured after the two exact container removals on 2026-11-20:

- RAM: 30 GiB total, 12 GiB used, 15 GiB free, 18 GiB available.
- Swap: 8.8 GiB total, 7.1 GiB used, 1.7 GiB free.
- Memory PSI: `some` and `full` avg10/avg60/avg300 are all 0.00.
- Root filesystem: 929 GiB total, 300 GiB used, 582 GiB available.
- Docker: 18 containers (15 active); 22 images (11 active); 30 volumes (21 referenced); 14 networks. Docker reports 336.4 kB container size and 317 B reclaimable after removal.

The removed writable layers measured 834,023,397 and 1,492,325,576 bytes before removal, about 2.33 GB combined by decimal units. A before/after filesystem free-space delta was not captured, so no exact disk-reclaimed figure is claimed. Docker's current container accounting shows that the layers are gone. No swap setting, memory configuration or global Docker storage was changed. No memory leak diagnosis is made.

See `evidence/` for the initial sanitized Docker inventory. Current measurements are also reflected in `docker system df` and host command output collected during this cleanup.
