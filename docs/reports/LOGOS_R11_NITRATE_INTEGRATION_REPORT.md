# LOGOS R11 Nitrate Integration Report

**Baseline:** `f41cc5c0a3596a9b6abe09af5bfdc4263df79f0e`
**Date:** 2026-12-20
**Status:** PARTIAL — live service provisioned, mutation qualification blocked

## Environment

A disposable Docker network named `logos-r11-net` was created with a new
PostgreSQL 18.7 container and the official `penpotapp/admin-console:2.18`
image. The PostgreSQL container used a fresh database named `penpot`; no
existing Logos containers, volumes, or databases were changed. The Admin
Console image digest was:

`sha256:9b4cd6d0dc1b7f4cfbfe2a188b2a63989cc2b9886db0905dec545ef189084265`

The service log reported `Database migrations applied`,
`appVersion: 2.18.0`, and `Listening on: http://localhost:3000/`.

The service-to-service key was supplied through the process environment only.
No key or token was written to the repository.

## Live evidence

The following calls reached the real Admin Console service:

| Call | Result |
| --- | --- |
| `GET /api/connectivity` | HTTP 200, `{"licenses":false}` |
| `GET /api/identity` with `x-shared-key` | HTTP 200 with a persisted Nitrate identity |
| `GET /api/teams/<team-id>` | HTTP 200 with the seeded Team organization scope |
| `GET /api/organizations/<org-id>/summary` | HTTP 200 with the seeded organization and Team |
| `POST /api/organizations/<org-id>/add-team` | HTTP 403, license invalid or expired |

The service therefore ran and authenticated requests, but it did not accept a
Team scope mutation because the disposable database had no valid production
license bootstrap. The same license gate protects `remove-team`.

## Qualification result

The following R11 scenarios remain unqualified because the required mutation
could not be accepted by Nitrate:

- Move without active Project grants.
- Detach without active Project grants.
- Move or detach with active Project grants.
- Concurrent grant creation versus move.
- Concurrent grant revocation versus detach.
- Scope change versus protected File read or write.
- Nitrate timeout, unknown outcome, or unavailable service during a mutation.
- External success followed by a local PostgreSQL commit failure.
- Idempotent retry after a confirmed move or detach.

No live distributed success or atomicity claim is made. The observed HTTP 403
is a real Nitrate authorization rejection, not a stubbed result.

## Exact dependency blocker

A reusable live test needs one supported license bootstrap for the disposable
Admin Console database. It must provide a license accepted by the 2.18 Admin
Console validator, tied to the instance Nitrate identity, and it must be
created without production credentials. The required setup is:

1. Start disposable PostgreSQL and Admin Console containers on an isolated
   Docker network.
2. Apply Admin Console migrations.
3. Enroll or seed the instance identity using the supported license-manager
   flow, rather than inserting an unverified token directly into PostgreSQL.
4. Create two organizations, one Team, and a test owner through supported
   setup calls.
5. Point the backend at the Admin Console URI and the matching process-scoped
   shared key.
6. Run move/detach tests with controlled PostgreSQL synchronization and tear
   down the disposable containers after the run.

The repository does not provide a local license-manager service, test license,
credential, or documented offline bootstrap that can complete step 3 in this
environment. The implementation also does not expose a test-only bypass for
that gate, and adding one would change the production authorization contract.

## Security conclusion

The real service boundary is reachable and authenticates correctly. The live
mutation matrix is **BLOCKED** at license bootstrap, so R11 cannot claim live
cross-store move/detach evidence. PostgreSQL fail-closed behavior and the
resolver's Nitrate scope checks remain covered only by the existing source and
R9 regression evidence until a supported license bootstrap is supplied.
