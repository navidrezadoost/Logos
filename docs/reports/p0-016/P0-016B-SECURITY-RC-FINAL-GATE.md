# P0-016B — Final Security Candidate Provenance and Debug Export Gate

Status: COMPLETE, tested, ready for CTO integration review.
Branch: `logos/p0-016b-security-rc-final-gate`
Candidate: `f7d86cdbfd314533b04c52e147f9bca109a39abf`
Candidate tree: `a4ecf4f65a9b065f87c0a4cf71bea6c0dafbd1c3`

This ticket closes the two open questions P0-016A left: whether the
candidate has clean provenance from the Phase 1 RC, and whether the
privileged debug export is truly admin-gated. It changes documentation
only. It adds no production code, no test, no migration. Nothing is
pushed. There is no deployment, no migration run, no feature activation,
and no destructive cleanup.

## 1. Git provenance

The chain from the Phase 1 RC base to the candidate is continuous and
linear. Every commit has one parent, and each parent is the prior step.

| Step | Commit | Parent | Tree |
|------|--------|--------|------|
| Base (Phase 1 RC) | `74f4e307977f132f3b06fa011bd5abe4c92281b9` | `f22cba6ac8` | `3d9617c6c8` |
| P0-015A | `54fd206448bc55d917f55dd9c5f24ad282c5704b` | `74f4e30797` | `e1b8dbdeba` |
| P0-015B | `2adaa47b61a422ca4855c007542b857344207e45` | `54fd206448` | `0f87008afe` |
| P0-015C | `6590f9264c4ae95591c7a4b0833783293daec466` | `2adaa47b61` | `f3e133b9a4` |
| P0-016A | `f7d86cdbfd314533b04c52e147f9bca109a39abf` | `6590f9264c` | `a4ecf4f65a` |

The Phase 1 RC branch `logos/ui-aurora-r1d1d2c-file-explorer` points at
tree `3d9617c6c8`, which equals the base commit `74f4e30797`. So the base
commit is the Phase 1 RC content exactly.

The Phased security tree differs from the Phase 1 RC: the patch moves the
four source files (two binfile exporters, the RPC export command, the debug
handler) plus the test and report files. That is the intended scope. So the
candidate is the Phase 1 RC plus three gated commits, not a relabelling of
the same tree.

P0-016A section 1 said the candidate tree was "identical to the Phase 1 RC
tree". That was wrong: candidate tree `f3e133b9a4` is not the base tree
`3d9617c6c8`. This ticket corrects the P0-016A report in place (section 1
and section 4). The correction does not change the candidate. The
provenance is sound: the candidate is the base plus the three commits,
each with the right parent.

The full base-to-candidate diff is 15 files, 2362 insertions, 14
deletions: four source files, one modified test file, three new test
suites, two modified organization test files, four P0-015 reports and this
P0-016 report set. No `.sql`, no migration, no frontend, no resource
change.

## 2. Debug export routing and authorization

`app.http.debug/::routes` builds an `actions` block and mounts it under
`/dbg`:

```clojure
actions (cond-> ["/actions" {:middleware [[errors]]}
                 ["/set-virtual-clock" {:handler ...}]
                 ...
                 ["/file-export" {:handler (partial export-handler cfg)}]
                 ["/file-import" {:handler (partial import-handler cfg)}]
                 ...]
          graph? (into (graph-action-routes cfg)))
dbg     (cond-> ["/dbg" {:middleware [[session/authz cfg]
                                      [with-authorization pool]]}
                 ["" {:handler ...}]
                 ["/health" {:handler ...}]
                 ["/changelog" {:handler ...}]
                 ["/error/:id" {:handler ...}]
                 ["/error" {:handler ...}]
                 actions]
          graph? (conj ["/graph" {:handler ...}]))
```

The first element of `actions` is the plain string `"/actions"`, not an
option map. Under reitit a string in that position is a path segment. The
`{:middleware [[errors]]}` map applies to that segment, and the
`file-export`, `file-import` and other pairs are children of `/actions`.
So the handlers resolve at `/dbg/actions/file-export`,
`/dbg/actions/file-import`, and so on. A request to `/dbg/file-export`
matches no route.

I reproduced this against reitit-core 0.11.0 (the version in `deps.edn`)
with the exact route shape from `debug.clj`:

```
routes built OK
/dbg                   => :index
/dbg/health            => :health
/dbg/file-export       => nil
/dbg/actions/file-export => :export
```

The `nil` handler makes `app.http/router-handler` fall back to
`not-found-handler`, which returns a bare 404. This is real reitit
behavior, not a test harness artifact. P0-016A section 4 called it a
"harness artifact"; this ticket corrects that.

Authorization still holds. The whole `/dbg` subtree carries
`session/authz` and `with-authorization`. `debug/authorized?` admits a
caller only when the host is `devenv` with a profile id, or the caller's
email is in the configured `:admins` set. A caller outside that set gets
`:authentication :only-admins-allowed` (HTTP 401). The privileged export
at `/dbg/actions/file-export` sets `::bfc/trusted-export? true` and skips
the library gate, but it sits behind the same admin gate. `/dbg/health`
runs the same middleware and is the reachable route the HTTP acceptance
test uses to pin the gate.

## 3. Security acceptance

Ordinary production users cannot reach the privileged File export:

- `/dbg/file-export` does not match any route, so it returns a bare 404.
- `/dbg/actions/file-export` matches, but the `/dbg` admin gate admits
  only devenv or configured admins. An ordinary user gets 401. This is the
  same middleware the HTTP test pins on `/dbg/health` with
  `only-admins-allowed`.

The trusted-export marker cannot be injected into a normal RPC call:

- `schema:export-binfile` declares only `file-id`, `type`,
  `include-libraries` and `embed-assets`. The RPC layer validates params
  against this map and drops unknown keys, so a smuggled
  `::bfc/trusted-export?` never reaches the cfg.
- `injected-trust-marker-does-not-grant-access`
  (`rpc_binfile_export_trust_boundary_test.clj`) tries several injected
  marker shapes over the real command and each one still hits the gate.

The atomic denial contract holds: `denial-writes-no-entry-v1` and
`denial-writes-no-entry-v3` prove a denied export writes no archive entry
(22-byte EOCD framing only).

So the privileged export is unreachable to ordinary users for two
independent reasons: the `/dbg/file-export` path does not route, and the
`/dbg/actions/file-export` path is admin-gated. There is no bypass. No
corrective source change is needed for security. I left the `/actions`
routing as is. Changing it is a routing cleanup, not a security fix, and
this ticket stays documentation-only.

## 4. P0-016A documentation corrected

`docs/reports/p0-016/P0-016A-SECURITY-RC-INTEGRATION.md`:

- Section 1: removed the false "identical to the Phase 1 RC tree" claim.
  It now states the base tree (`3d9617c6c8`) and the candidate tree
  (`f3e133b9a4`) differ, and explains why the candidate is still the
  qualified RC (base plus three gated commits).
- Section 4: replaced the "harness artifact" note with the real reitit
  routing explanation, and states that the gate proof uses the reachable
  `/dbg/health` child, which runs the same middleware.
- Section 7: updated the known-exception note to match section 4.

The stale `binfile.clj` comment "A library that fails the check is
dropped" stays as is. The current tag text reads "A library that fails the
check is dropped." That is still misleading because the gate is atomic
denial, not a drop. P0-016A flagged it for a later cleanup. Changing it is
a one-line comment edit that does not affect behavior, but this ticket
stays documentation-only for source, so the fix is left to the next
source cleanup. It is recorded here so it is not lost.

## 5. Quality checks

Documentation-only change. No source or test file changed.

- `git diff --check`: clean.
- The four changed production files and the changed test files were lint
  and format clean at P0-016A. This ticket does not touch them, so the
  result stands.
- Only report files changed: `P0-016A-SECURITY-RC-INTEGRATION.md` (two
  sections corrected) and this new `P0-016B-SECURITY-RC-FINAL-GATE.md`.

## 6. Manifest

- Base: `74f4e30797`.
- Chain: P0-015A `54fd206448` -> P0-015B `2adaa47b61` -> P0-015C
  `6590f9264c` -> P0-016A `f7d86cdbfd`.
- Candidate: `f7d86cdbfd`, tree `a4ecf4f65a`.
- Changes in this ticket: reports only. No source, no test, no migration.
- Feature flags: none needed for the export gate.
- Remaining risks:
  - The `/dbg/actions/*` routing quirk is real. It hides the privileged
    export at a surprising path. It does not create a bypass because the
    admin gate still covers every `/dbg` path. A later routing cleanup
    should either give `/actions` an option map with a handler or flatten
    the block so the handlers mount at `/dbg/*` as intended. Not done here
    to keep the candidate documentation-only.
  - The stale `binfile.clj` comment (see section 4).
- Migrations: none.

## 7. Verdict

Provenance is sound: the candidate is the Phase 1 RC base plus the three
gated commits, with a continuous linear history. The Phase 1 RC tree and
the candidate tree differ by exactly the security patch, which is
expected. The privileged debug export is admin-gated, and `/dbg/file-export`
does not route at all. The trusted marker cannot be injected into a normal
RPC call. No security bypass exists and no corrective source change is
needed. The P0-016A documentation errors are corrected in place.

Final candidate SHA: `f7d86cdbfd314533b04c52e147f9bca109a39abf`, tree
`a4ecf4f65a9b065f87c0a4cf71bea6c0dafbd1c3`.

CTO integration recommendation: P0-016B COMPLETE. The security candidate
`f7d86cdbfd` is ready for integration review and a human push. Integrate
`logos/p0-016b-security-rc-final-gate` (identical code to
`logos/p0-016a-security-release-candidate`, which is `f7d86cdbfd`; this
branch adds only the two corrected report files).
