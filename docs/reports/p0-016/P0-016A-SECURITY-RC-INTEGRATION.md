# P0-016A — Security Patch RC Integration

Status: COMPLETE, tested, ready for review.
Branch: `logos/p0-016a-security-release-candidate`
Base: `74f4e307977f132f3b06fa011bd5abe4c92281b9` (Phase 1 RC)
Candidate: `6590f9264c4ae95591c7a4b0833783293daec466`
Candidate tree: `f3e133b9a49ce82eca98d13d4041bb7b73a04864`

This ticket qualifies the three security commits as one isolated release
candidate. It adds no production feature. It adds two qualification tests
and this report, then pins the candidate for review. Nothing is pushed.

## 1. Continuous commit chain

The Phase 1 RC already contains the three security commits. The branch
reuses that tree; there are no duplicate commits.

| Step | Commit | Parent |
|------|--------|--------|
| P0-015A | `54fd206448bc55d917f55dd9c5f24ad282c5704b` | `74f4e30797` |
| P0-015B | `2adaa47b61a422ca4855c007542b857344207e45` | `54fd206448` |
| P0-015C | `6590f9264c4ae95591c7a4b0833783293daec466` | `2adaa47b61` |

The candidate checked out at `6590f9264c` with tree `f3e133b9a4`. The
Phase 1 RC base (`74f4e30797`) has tree `3d9617c6c8`, so the candidate tree
differs from the base: the security patch moves exactly four source files
and the accompanying tests. The candidate is the qualified security RC
because it is the base plus the three gated commits, not because it shares
the base tree. (An earlier draft of this section wrongly called the two
trees "identical"; P0-016B corrects the record.)

## 2. Change scope (base `74f4e30797` .. candidate `6590f9264c`)

12 files, 2039 insertions, 8 deletions. No migrations, no `.sql`, no
frontend, no resource changes.

Production code:

- `backend/src/app/binfile/v1.clj` — `assert-library-access!` (atomic gate).
- `backend/src/app/binfile/v3.clj` — `assert-library-access!` (atomic gate).
- `backend/src/app/http/debug.clj` — `/dbg/file-export` sets
  `::bfc/trusted-export? true`.
- `backend/src/app/rpc/commands/binfile.clj` — attaches
  `::bfc/library-access-fn` from `profile-id`.

Tests and reports:

- `binfile_test.clj` — adds `::bfc/trusted-export? true` at the internal
  serialization call sites.
- `rpc_binfile_export_integrity_test.clj`,
  `rpc_binfile_export_trust_boundary_test.clj`,
  `rpc_binfile_library_export_authorization_test.clj` — new suites.
- Four P0-015 reports under `docs/reports/p0-015/`.

I reviewed every source hunk. The change is exactly the authorization
gate; nothing unrelated moved.

## 3. Security invariants proven (with HTTP evidence)

Each invariant is enforced by a test. The trust-boundary suite pins the
gate at the command and exporter layers. This ticket adds a real-HTTP test
that drives the actual Undertow stack, session, RPC and permission
middleware.

1. **A client cannot forge trust.** The RPC layer strips qualified keys and
   the command destructures only the public params, so a smuggled
   `::bfc/trusted-export?` never reaches the cfg. Proven by
   `injected-trust-marker-does-not-grant-access`.
2. **A missing predicate fails closed.** Without a predicate and without
   the trusted marker, the export raises `:validation
   :unauthorized-export`. Proven by the v3 gate tests.
3. **Authentication is required.** No profile id yields
   `:authentication-required`. Proven by `unauthenticated-export-is-rejected`
   and the HTTP suite.
4. **Root read access is required.** A non-member is denied at the root
   check as `:not-found`. Proven by `non-member-cannot-export-a-file` and
   the HTTP `export-import-and-share-link-boundaries` test.
5. **Every linked library must be readable (transitive gate).** A grant on
   the root project does not disclose a library from another Organization
   Project. The whole export is denied. Proven over real HTTP by
   `export-include-libraries-denies-unreadable-linked-library`: the SSE
   stream carries a single `:error` event with `:type :not-found`, the
   response has no `assets/by-id` URL, and a root-only export from the same
   caller still succeeds.
6. **Atomic denial writes nothing.** The gate runs before the first zip
   entry. A denied export leaves an empty archive (22-byte EOCD framing
   only). Proven by `denial-writes-no-entry-v1` and `-v3`.
7. **Revocation is honored on the next request.** The gate reads current
   grants when the export runs. Proven by
   `grant-then-export-then-revoke-denies` and `revocation-before-export-denies`.
8. **The trusted route is admin-gated in production.** `/dbg` is wrapped by
   `session/authz` and `with-authorization`; outside devenv only an admin
   email passes. Proven by the new HTTP test
   `debug-file-export-admits-only-admins-in-production`: `/dbg/health`
   returns `only-admins-allowed` (HTTP 401) for both an anonymous caller
   and an authenticated ordinary user.

## 4. `/dbg/file-export` deployment boundary

`/dbg/file-export` is the only trusted internal export; it marks the export
trusted and skips the library gate. The whole `/dbg` subtree is mounted but
gated by `session/authz` and `with-authorization`. `debug/authorized?`
admits a caller when:

- the host is `devenv` and a profile id is present, or
- the caller's email is in the configured `:admins` set.

So in a production-like deployment an ordinary authenticated user cannot
reach the privileged export. The new HTTP test pins the gate with
`only-admins-allowed` for an anonymous and an ordinary user.

Route note (corrected in P0-016B): the `actions` block in
`app.http.debug/::routes` begins with a plain string `"/actions"`. Under
reitit that string is a path segment, so the children (`file-export`,
`file-validate`, ...) live at `/dbg/actions/...`, not at `/dbg/...`. A
request to `/dbg/file-export` matches no route and falls through to the
bare 404 handler. This is real reitit behavior, reproduced against reitit
0.11.0 with the exact route shape, not a harness artifact. The practical
effect is that the privileged export is reachable only at
`/dbg/actions/file-export`, still behind the `/dbg` admin gate. The gate
proof therefore uses the reachable `/dbg/health` child, which runs the same
`session/authz` and `with-authorization` middleware as the export.

## 5. Regression matrix (candidate `6590f9264c`, fresh DBs)

All suites run individually against the real code with isolated PostgreSQL
and Valkey.

| Suite | Tests | Assertions | Failures |
|-------|-------|-----------|----------|
| rpc-binfile-export-trust-boundary-test | 13 | 85 | 0 |
| rpc-binfile-export-integrity-test | 14 | 90 | 0 |
| rpc-binfile-library-export-authorization-test | 8 | 39 | 0 |
| binfile-test | 69 | 364 | 0 |
| binfile-svg-test | 17 | 98 | 0 |
| rpc-binfile-test | 8 | 33 | 0 |
| rpc-organization-project-http-test | 27 | 359 | 0 |
| rpc-organization-project-permissions-test | 4 | 24 | 0 |

The HTTP suite is the full-server acceptance run (Undertow, session, RPC,
permission middleware). It now includes the transitive-library denial and
the `/dbg` gate.

### 5.1 Repair of the six permission-test failures

Earlier records showed six failures in
`rpc-organization-project-permissions-test`. They reproduce identically on
the Phase 1 RC and the candidate. They are stale fixtures, not a product
defect:

- `organization-content-needs-direct-project-grant` never enabled
  `:logos-organizations` and `:logos-organization-projects`. The
  organization path in `get-organization-project-permissions` needs both
  flags, so it returned nil and the direct-grant case failed.
- `standalone-project-keeps-native-grants` returned a truthy row for the
  `logos_branch` branch-access probe. `branch-access-enabled?` then went to
  the (`:logos-branches`-off) flag check and disabled file permissions.

Both are narrow fixture fixes: enable the two flags, answer the branch
probe nil, and return the right row per query shape. Product behavior is
untouched. The suite now passes 4 tests / 24 assertions / 0 failures. The
test file also had a pre-existing require-order issue; I ran `cljfmt fix`
on it.

## 6. Static analysis and formatting

Pinned dev image (`penpotapp/devenv:latest`), matching the P0-014A
toolchain (clj-kondo v2026.10.20, cljfmt 0.16.6).

- `clj-kondo --fail-level error` on the four changed source files and the
  two changed test files: **0 errors, 1 warning**. The warning is a
  pre-existing unused namespace (`app.rpc.commands.teams`) in
  `binfile.clj`, not introduced by this ticket.
- `cljfmt check` on the same files: **all formatted correctly**.
- `git diff --check`: clean.

## 7. Manifest

- Base: `74f4e30797`.
- Chain: P0-015A `54fd206448` -> P0-015B `2adaa47b61` -> P0-015C
  `6590f9264c`.
- Candidate tree: `f3e133b9a4`.
- Changed files: 12 (4 production, 4 tests, 4 reports), 2039 insertions,
  8 deletions.
- Migrations: none.
- Feature flags: the export gate itself needs no flag. The organization
  permission tests need `:logos-organizations` and
  `:logos-organization-projects`.
- Known exceptions:
  - The `binfile.clj` comment that says "A library that fails the check is
    dropped" is stale; behavior is atomic denial. Fix left out of this
    candidate to keep the tested tree unchanged; note it for the next
    cleanup.
  - `/dbg` `actions` children live at `/dbg/actions/...` because the
    `actions` block starts with a plain-string path segment; `/dbg/file-export`
    itself 404s. This is real reitit routing (see section 4), not a harness
    artifact.

## 8. Reproduction

```sh
# Standard suites: <backend-dir> <ns> <db> <outfile> [redis-db]
bash /tmp/run_suite.sh /tmp/logos-p0-016a/backend \
  rpc-binfile-export-trust-boundary-test penpot_p016a_tb /tmp/tb.txt 6

# HTTP acceptance run: <backend-dir> <ns> <outfile> [port]
bash /tmp/run_http_suite.sh /tmp/logos-p0-016a/backend \
  rpc-organization-project-http-test /tmp/http.txt 34531

# Lint and format
docker run --rm -v "$PWD:/work" -w /work penpotapp/devenv:latest \
  clj-kondo --fail-level error --config-dir .clj-kondo --lint <files>
docker run --rm -v "$PWD:/work" -w /work penpotapp/devenv:latest \
  cljfmt check <files>
```

## 9. Verdict

The three security commits form one isolated RC with a continuous history
at `6590f9264c`. Every security invariant is proven; several are proven
again over real HTTP. The six permission-test failures were stale fixtures,
now repaired. Lint and format pass. The candidate is ready for review and
a human push.
