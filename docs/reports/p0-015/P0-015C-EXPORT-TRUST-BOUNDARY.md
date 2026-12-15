# P0-015C — Trusted Export Boundary & Revocation Qualification

Status: COMPLETE, tested, ready for review.
Branch: `logos/p0-015c-export-security-qualification`
Base: `2adaa47b61a422ca4855c007542b857344207e45` (P0-015B), itself based
on `74f4e30797` (the Phase 1 release candidate).

This ticket qualifies the P0-015B export gate. It adds no production code.
It adds one test suite (`rpc-binfile-export-trust-boundary-test`) and this
report. Every claim below is backed by a test that runs against the real
code.

## 1. Scope

P0-015B made the binfile export fail closed: an `:include-libraries` export
either serializes every linked library the caller may read or refuses the
whole archive. The gate trusts a caller only when the export cfg carries
`::bfc/trusted-export? true`, or authorizes each linked library through a
`::bfc/library-access-fn` read predicate the caller supplies.

This ticket answers four questions that P0-015B left implicit:

1. Can a client turn a user export into a trusted export?
2. Which callers reach the export, and how is the trusted route gated?
3. Does a revoked grant take effect on the next export?
4. Does the atomic-denial contract hold at the byte level, for both v1
   and v3?

## 2. Export entry points and the trusted boundary

`app.binfile.v3/export-files!` is the only serializer for the export RPC.
Two production callers reach it.

**`app.rpc.commands.binfile/export-binfile`** (RPC `export-binfile`, SSE).
It runs `files/check-read-permissions!` on the **root** file, then attaches
`::bfc/library-access-fn` built from the caller's `profile-id`, then calls
`bf.v3/export-files!`. It never sets `::bfc/trusted-export?`. Its param
destructure reads only `:type`, `:file-id`, `:include-libraries` and
`:embed-assets`; no param map is merged into the cfg.

**`app.http.debug/export-handler`** (`/dbg/file-export`). It sets
`::bfc/trusted-export? true` unconditionally and exports arbitrary
`file-ids`.

A source scan confirms the trusted marker has **one** setter, `debug.clj`
line 374:

```
$ grep -rn "trusted-export" backend/src/
backend/src/app/http/debug.clj:374:            (assoc ::bfc/trusted-export? true)
backend/src/app/binfile/v3.clj:433 ...(docstring)
backend/src/app/binfile/v3.clj:441:(::bfc/trusted-export? cfg)
backend/src/app/binfile/v1.clj:335 ...(docstring)
backend/src/app/binfile/v1.clj:341:(::bfc/trusted-export? cfg)
```

No request path can set it. The RPC layer strips qualified keys
(`d/without-qualified`), and the command never reads the key even if it
survived. The gate also denies when it receives neither a predicate nor the
marker (`:validation :unauthorized-export`), so a missing predicate is not
treated as trust.

`app.binfile.v1/export-files!` has no client caller. It carries the same
gate as defense-in-depth: its `:v1/metadata` section runs
`assert-library-access!` first, so a future caller inherits the contract.

### 2.1 `/dbg` authorization classification

`/dbg` runs the `with-authorization` middleware, which calls
`app.http.debug/authorized?`:

```clojure
(or (and (= "devenv" (cf/get :host)) profile-id)
    (let [profile (ex/ignoring (profile/get-profile pool profile-id))
          admins  (or (cf/get :admins) #{})]
      (contains? admins (:email profile))))
```

The classification, pinned by tests:

- **Unauthenticated**: denied on every host. Both branches fail.
- **devenv host**: any authenticated user passes. Dev-only.
- **Production host**: only an email in `:admins` passes. A normal
  authenticated user is denied.

The `/dbg` export has no per-file read check. That is the admin boundary: an
admin may export any file. The trusted marker names that decision in the
cfg.

## 3. Client input cannot inject trust

`th/command!` drives the registered `export-binfile` method. The tests feed
the attacker a root file that links a victim library in another Organization
Project the attacker cannot read. They then smuggle each of these as RPC
params and consume the SSE stream:

- `::bfc/trusted-export? true`
- `:app.binfile.common/trusted-export? true` (plain qualified key)
- `:trusted-export? true` (unqualified)
- `::bfc/library-access-fn (constantly true)`
- `::bfc/ids #{attacker-root :victim-lib}`

Every case is denied with `:type :not-found`, and the stream carries no
`:end` artifact. The command only ever assembles the predicate from the
caller's `profile-id`, so the smuggled keys change nothing.

`export-binfile` returns an SSE response and builds the archive lazily. The
gate raises inside the stream, which `sse/response` turns into an `:error`
event. The tests consume the stream and read that event.

The suite also pins the two other authentication outcomes:

- **No profile id**: `:authentication :authentication-required`, raised by
  the RPC authentication wrapper before the method runs.
- **Authenticated non-member**: `:not-found` at the root read check, before
  the library gate runs.

## 4. Revocation timing

The gate reads grants when the export runs, then the command builds and
streams the archive. The timing contract:

| Case | Result | Test |
|------|--------|------|
| Grant live at export time | archive produced | `grant-then-export-then-revoke-denies` (first half) |
| Grant revoked before export starts | denied `:not-found` | `revocation-before-export-denies`, `grant-then-export-then-revoke-denies` (second half) |
| Revoked after the archive completes | export keeps the result (see §6) | not a per-export guarantee |

`grant-then-export-then-revoke-denies` grants the attacker a project
viewer role, exports, deletes the `project_profile_rel` row, and exports
again. The first export succeeds and the second is denied. This is the
next-request contract: a request that starts after the revocation is
refused, and a request that already started keeps the grants it read.

The gate runs before it writes any entry (see §5), so it always sees a
revocation that commits before the export begins. It never caches grants
across requests.

## 5. Atomic denial holds at the byte level

A denied export must not leak partial content. The tests pin this for both
serializers.

- **v3**: `bf.v3/export-files!` runs `assert-library-access!` at the top of
  `export-files`, before the first `write-entry!`. For an unreadable
  library it throws `:not-found` and writes **no archive entry**. The zip
  close still emits a 22-byte empty end-of-central-directory record, so the
  test asserts zero entries rather than zero bytes.
- **v1**: the same contract in the `:v1/metadata` section. It throws and
  writes no entry.

The trust boundary is exact. The same unreadable library does not block an
export that carries `::bfc/trusted-export? true` (`trusted-export-skips-gate`).
And an export with neither a predicate nor the marker fails closed with
`:validation :unauthorized-export` (`missing-predicate-fails-closed`).

The completeness proof lives in P0-015B's integrity suite: an authorized
archive that imports back has no dangling references. This ticket adds the
byte-level denial proof.

## 6. Residual risks

- **Gate scope is transitive libraries only.** `bfc/get-libraries` returns
  the linked libraries reachable from the root ids, not the roots
  themselves. The gate therefore checks the linked set. The root is
  authorized separately by `files/check-read-permissions!` in the command,
  before the stream starts. A root the caller cannot read never reaches the
  gate. This is safe, but the gate's stated scope is the union of the
  transitive libraries, not the root ids.
- **No set-wide lock.** The gate reads grants once, then serializes each
  library. A grant revoked *after* the gate read and *before* the exporter
  serializes that library keeps working for that export. This matches the
  next-request contract and gives no retroactive guarantee. Closing it
  would need a snapshot or a single lock, which is out of scope here.
- **`/dbg` is arbitrary-file**. The admin route exports any file with the
  trusted marker and no per-file read check. That is the admin boundary,
  gated by `:admins` in production and by any authenticated user in
  devenv. Devenv must not face untrusted users.

## 7. Baseline failure qualification

`rpc-organization-project-permissions-test` fails on both the baseline
(`74f4e30797`) and the candidate (P0-015C on `2adaa47b61`):

| Tree | Result |
|------|--------|
| baseline `74f4e30797` | 4 tests, 24 assertions, **6 failures** |
| candidate (P0-015C) | 4 tests, 24 assertions, **6 failures** |

The failures are at identical lines: `organization-content-needs-direct-project-grant`
lines 74, 75, 76, 77, and `standalone-project-keeps-native-grants` lines
35, 36.

Root cause: the test namespace has **no `state-init` fixture** and never
enables `:logos-organizations` or `:logos-organization-projects`. Those
flags are absent from `flags/default`, so the org-scoped permission path is
inert, and the `with-redefs` DB mocks (`{:id project-id}`, one-row `exec!`)
do not match the shapes the real helpers read. The failing assertions
exercise `projects`/`files` permission helpers directly, never the export
path. P0-015C adds no `src` change, so the identical results prove the
failures are pre-existing test-harness defects, not an export regression.

These failures are not release-blocking for P0-015. They should be fixed
separately by adding the org flags and correcting the mock shapes.

## 8. Verification

Each suite ran alone against a fresh database.

| Suite | Tests | Assertions | Failures |
|-------|-------|------------|----------|
| `rpc-binfile-export-trust-boundary-test` (new) | 13 | 85 | 0 |
| `rpc-binfile-export-integrity-test` | 14 | 90 | 0 |
| `rpc-binfile-library-export-authorization-test` | 8 | 39 | 0 |
| `binfile-test` | 69 | 364 | 0 |
| `binfile-svg-test` | 17 | 98 | 0 |
| `rpc-binfile-test` | 8 | 33 | 0 |
| `rpc-organization-project-permissions-test` | 4 | 24 | 6 (== baseline, see §7) |

`git diff --check` is clean. Parentheses balance at zero. `clj-kondo`,
`cljfmt` and `bb` are not installed in this environment, so the format
checker did not run; the file follows the house style (two-space indent,
`;;` comments).

## 9. Commits

P0-015C adds one test file and this report. It changes no production code.
