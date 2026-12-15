# LOGOS-P0-002B-R1 execution report

## Summary

The task is **incomplete**. Comparator hardening and the existing Common-runtime regression were completed. The isolated persistence backend could not be started: the official amd64 backend image resolved to a digest but its pull made no layer progress for 262 seconds and no local image became available. The dedicated Compose file passed `docker-compose config --quiet` with validation-only placeholder values; no Compose resources were created. Host preflight also showed low available memory and exhausted swap. No isolated Compose project or database was created, and the protected R1 stack was not contacted or modified.

## Answers

1. GF-006 is not backed by PostgreSQL in this run; it did not execute.
2. Multiple revisions did not survive a fresh reload; no file was created.
3. Source checks reject a future revision and a version mismatch; a lower stale revision passes the explicit guard. Runtime stale/duplicate behavior is unknown.
4. Numeric values compare exactly by default, with explicit categories and opt-in per-category tolerances. Penpot's 0.001 absolute `close?` helper is local to its call sites and does not justify a global serialization tolerance.
5. No change operation is fully qualified.
6. Seven critical shape/page operations are partial; the other 34 are source-traced only.
7. GF-001…005 Common document fixtures passed; no storage or archive persistence format round trip ran.
8. Comparator precision tests ran and passed. Reference negative tests and persistence property tests did not execute.
9. Existing harness remains functional for GF-001…005 and reports GF-006 blocked.
10. The first narrow Rust migration is not ready for evaluation; the persistence contract remains incomplete.
11. The main gaps are isolated backend startup, real GF-006, live revision/conflict/idempotency/concurrency behavior, critical operation calls, storage evidence, archive testing, and negative/property tests.
12. The pinned source stayed clean. Existing R1 runtime/database and all other protected services were left untouched.

## Acceptance gates

| Gate | Status | Evidence |
|---|---|---|
| R1-B0 | PASS | Source commit matches pin; final git status clean |
| R1-B1 | BLOCKED | No isolated backend/database started |
| R1-B2 | BLOCKED | GF-006 did not execute |
| R1-B3 | BLOCKED | No persisted revisions/reload |
| R1-B4 | PARTIAL | Source guard traced; stale/duplicate runtime cases absent |
| R1-B5 | PARTIAL | Comparator exact/category policy and tests; no empirical reference precision |
| R1-B6 | BLOCKED | No live critical change contracts |
| R1-B7 | PASS | All 41 catalog entries have explicit states; none claimed qualified |
| R1-B8 | BLOCKED | No isolated PostgreSQL evidence |
| R1-B9 | BLOCKED | Native archive round trip not run |
| R1-B10 | BLOCKED | Reference negative tests not run |
| R1-B11 | BLOCKED | Persistence properties not run |
| R1-B12 | PARTIAL | GF-001…005 pass; GF-006 blocked |
| R1-B13 | PASS | No protected source/runtime/data changes detected |
| R1-B14 | PARTIAL | Sanitized docs and ZIP created; live runtime evidence absent |

## Test evidence

- Python harness tests: 11/11 passed (`comparator-python-tests.txt`).
- Comparator self-tests: 10/10 passed (`comparator-self-test.json`).
- Common reference fixtures: GF-001…GF-005 pass; GF-006 blocked (`reference-regression-GF-001-006.json`).

**PERSISTENCE CONTRACT INCOMPLETE**
