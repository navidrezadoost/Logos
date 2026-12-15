# Resource and image diagnosis

## Before R2 startup

The initial host sample showed 30 GiB RAM, about 2.1 GiB available, and 8.8 GiB swap fully used. Disk had about 583 GiB free. Existing R1 and R0 dev stacks consumed most host memory; their containers were not restarted or stopped. CPU pressure was low in the sampled status.

The official backend image pull from R1 remained unavailable. The local digest-pinned image `penpotapp/devenv@sha256:47f60262ec3a3098347eddb7308cf17fe7b4ab53e85cb911693843881b7b3013` was available. PostgreSQL 18.6 and Valkey 8.1.10 digests were also local.

## Chosen resource plan

R2 reused the local dev image and source checkout, mounted source read-only, and copied only the Maven and Git dependency caches into an R2-owned directory. The classpath resolved offline. The runtime includes only backend, PostgreSQL, Valkey, and a short-lived test runner. Backend workers, frontend, renderer, exporter, and mail services were not started.

| Service | Limit | Final sample |
|---|---:|---:|
| Backend | 1,280 MiB | 818.8 MiB |
| PostgreSQL | 384 MiB | 37.9 MiB |
| Valkey | 96 MiB | 4.8 MiB |
| Host available RAM | — | about 1.4 GiB |
| Swap | — | 8.8 GiB used; effectively exhausted |

An initial test client placed inside the backend container caused that R2 backend container to be OOM-killed. No request data had been created at that point. The backend was restarted within R2, then test clients ran in separately capped short-lived containers. A first backend metaspace cap also proved too small; a revised heap/metaspace budget passed readiness. Neither event touched R1 or R0.

See `evidence/resources-after-tests.txt`, `evidence/protected-containers-final.txt`, and the sanitized runner logs.
