# Resource forensics — P0-006R-R1

Checked 2026-11-20 15:23 UTC. All checks were read-only.

## Snapshot

- RAM: 30 GiB total, 29 GiB used, 1.1 GiB free, 1.8 GiB available.
- Swap: 8.8 GiB total; 8.8 GiB used; 328 KiB free.
- Memory PSI: `some avg10=0.00`, `full avg10=0.00` in the first sample; a later
  check showed `some avg10=3.62`, `full avg10=3.61` (percent time stalled).
- `vmstat 1 5` showed swap-in up to 116 KiB/s and one 373 KiB/s swap-out
  sample. Swap use changed by less than 200 KiB over that sample set.
- Disk: root volume 929 GiB, 580 GiB available. `/tmp` had 7.4 GiB available.
- No listener on 4174, 4175, 5432, 5433, or 6380. Port 6379 is occupied.

## Largest processes

`ps -eo pid,ppid,rss,%mem,comm --sort=-rss` showed these six JVMs at the top:

| PID | RSS | Evidence / classification |
|---:|---:|---|
| 446384 | 4.65 GiB | Java child of Penpot frontend watch process; Penpot ClojureScript compiler. |
| 438878 | 3.85 GiB | Java, Penpot Clojure runtime/classpath. |
| 89170 | 3.10 GiB | Java with Penpot WASM profiling options. |
| 98044 | 0.92 GiB | Java with Penpot dev environment logging configuration. |
| 415159 | 0.83 GiB | Java with Penpot dev environment logging configuration. |
| 1270002 | 0.78 GiB | Java with Clojure basis under `/home/penpot`. |

The largest JVM is part of an existing six-hour Penpot watch session in a
separate `/home/penpot/penpot` environment (its command runs
`clojure -M:dev:shadow-cljs watch`). The next large processes are also existing
Java/IDE/browser processes. They are not children of this recovery task. No
process was stopped or signalled. The watch session has low but nonzero CPU
use, so it cannot be treated as a confirmed abandoned job.

Other notable RSS: esbuild 369 MiB, Chrome 576 MiB, VS Code 546 MiB, Firefox
343 MiB, and multiple additional browser and editor processes.

## Pressure and OOM evidence

The later PSI sample shows active memory stalls. Swap-in activity continued,
but swap use was nearly flat during the five-second sample. This indicates
ongoing pressure, with exhaustion mostly accumulated before the sample.

Kernel journal for 2026-11-20 records a memory-cgroup OOM at 15:31 +03:30
(12:01 UTC): a Java process in an existing Docker scope was killed after the
cgroup reached its limit. This R1 task ran no Docker command and did not touch
that scope. This is evidence of a prior cgroup OOM, not a host-wide OOM during
the R1 checks.

## Safe recovery options

No safe task-owned idle process was found. The highest-yield reversible
option is for the owner of the separate Penpot watch session to stop it from
its own terminal after confirming it is no longer needed. Its JVM alone held
4.65 GiB RSS at the check; actual reclaimed memory may differ. Other large
JVMs and browser/editor processes also belong to existing sessions and should
only be closed by their owner. Recheck `free -h`, `/proc/pressure/memory`,
`vmstat 1 5`, and swap after any owner-approved cleanup. Do not use `swapoff`
or alter swap configuration.

## Reproducible commands

```sh
free -h
cat /proc/pressure/memory
vmstat 1 5
ps -eo pid,ppid,rss,%mem,comm --sort=-rss | head -35
df -h
ss -ltnp
journalctl -k --since '2026-11-20 00:00:00' --no-pager
```
