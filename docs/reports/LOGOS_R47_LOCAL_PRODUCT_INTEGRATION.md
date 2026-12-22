# LOGOS R47 — Local Product Integration Assessment

**Branch:** `development`
**Starting HEAD:** `55b4b12d7e8e8b6c55555bb1f29f79c017054379`
**Fresh remote SHA:** `01509b333175b00b941a61abe7e55ea21baf1f72`
**Working tree before R47 docs:** clean except the preserved untracked R33 report
**Push/deployment:** not performed

## Environment

The canonical checkout is:

`/home/navidrezadoost/Documents/Github/logos-development-canonical`

The normal shared devenv infrastructure was not used because it owns persistent
developer data. R47 used a temporary Docker network, `r47-net`, with separate
identities:

| Service | Identity and port |
|---|---|
| PostgreSQL | container `r47-postgres`, PostgreSQL 18, database `logos_r47`, role `logos_r47`, internal port 5432 only |
| Valkey | container `r47-valkey`, logical database 2, internal port 6379 only |
| Backend | container `r47-backend`, HTTP `127.0.0.1:16060` mapped to container port 6060 |
| Object storage | Backend filesystem path `/tmp/logos-r47-assets` inside the temporary backend container |

No R16, P0011B, P014A or developer database was used. No persistent developer
volume was reset or truncated.

## Product and API journeys

| Journey | Result | Evidence |
|---|---|---|
| Backend readiness | PASS | `GET /readyz` returned HTTP 200 `OK`. |
| Registration preparation | PASS | `prepare-register-profile` returned HTTP 200 and a registration token. |
| Registration completion | BLOCKED | `register-profile` returned `nitrate-unavailable`; live Nitrate is outside the approved scope. |
| Sign-in and session cookie | PASS | A controlled isolated profile was seeded in `logos_r47`; `login-with-password` returned HTTP 200 and an `auth-token` cookie. |
| Organization creation | PASS | `create-logos-organization` returned an active owner membership and Organization ID. |
| Organization listing | PASS | `get-logos-organizations` returned the created Organization and owner role. |
| Organization Project listing | PASS | A controlled isolated Project fixture was created; `get-logos-organization-projects` returned the Project with owner/admin/edit authority. |
| Frontend browser routes | BLOCKED | `frontend/node_modules` and generated `frontend/resources/public/index.html` are absent; no frontend dev server could be started without installing/building dependencies. |
| Branch creation/review UI | NOT TESTED | The browser frontend was unavailable. Backend HTTP coverage exists in R46 but was not repeated as a browser journey here. |

The SQL fixture used for the Project listing was limited to the temporary R47
database and did not touch source files, migrations or shared data.

## Integration findings

The Backend starts against an isolated PostgreSQL/Valkey pair and serves the
same-origin RPC API. Authentication, Organization creation and Organization
listing work through the real HTTP stack. Organization Project listing also
works when the required isolated Team, Project and direct owner relation are
present.

The registration completion path calls the live Nitrate integration and fails
closed when that service is unavailable. This is expected under the approved
product boundaries and is a release dependency, not a permission workaround.

The Frontend could not be exercised. The checkout has no installed frontend
package tree or generated public application bundle. Installing dependencies or
building the application would be a separate environment preparation step and
was not silently treated as product success.

No production or authorization source changes were made in R47. The following
security rules remain in force from R45B/R46:

- Direct Project grant precedes Organization governance and gated Team fallback.
- Organization governance visibility does not grant Project administration.
- Direct Viewer access remains read-only.
- Main Merge requires direct Project edit authority.
- Revoked grants and memberships fail closed.
- Team-derived runtime remains disabled.
- Native standalone Penpot authorization remains unchanged.

## Validation performed

- Fresh remote verification through the configured local proxy.
- Canonical branch and HEAD verification.
- Temporary service readiness checks for PostgreSQL and Valkey.
- Backend `/readyz` request.
- Registration, login, Organization and Organization Project RPC requests.
- Existing R46 Backend and isolated suite results remain the latest regression
  evidence; no source code changed during R47.

## Classification

**R46 Local Backend Qualification: PASS**
**R47 Product Integration: PARTIAL**
**Hosted CI for unpublished HEAD: PENDING**
**Issue #150 Product Release: PARTIAL / NO-GO**
**Team-derived Runtime: DISABLED**
**Nitrate Licensing: UNRESOLVED**
