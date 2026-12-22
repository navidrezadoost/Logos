# LOGOS R60 — Build and Publication Readiness

**Date:** 2026-12-22
**Branch:** `development`
**Starting HEAD:** `48a2c936a9e4ef3acd2f7f3cae26c5c23973fb9c`
**Final HEAD before the R60 commit:** `48a2c936a9e4ef3acd2f7f3cae26c5c23973fb9c`
**R60 qualification commit:** `0db6111f5cc61726ce50b8c5838e08f49d9200b4`
**R60 metadata follow-ups:** `60b8a4efe0974ca554f9b4e7fdf30dbb5c9f5642`, `b5b45f601edfb51991b1c1c3e731ef181f044b03`, and `582c78bc70b8b6acc44d8a1034562254da5152ac`
**Current R61 starting HEAD:** `582c78bc70b8b6acc44d8a1034562254da5152ac`
**Remote development SHA:** `01509b333175b00b941a61abe7e55ea21baf1f72`

## Decision

**R60 Engineering Qualification: PARTIAL.** The pinned WASM and Frontend
builds now pass locally, and the five ClojureScript formatting findings were
closed with formatting-only changes. Fresh remote verification succeeded through the approved process-local
HTTP proxy. The shared Backend assertion-count discrepancy is documented but not
fully attributable without the old runner output.

**Git Publication Readiness: CONDITIONAL GO.** Human approval and Hosted CI
remain required; fresh remote ancestry is verified. No publication is authorized by this report.

**Hosted CI for unpublished HEAD: PENDING.**

## Git integrity

- `git branch --show-current`: `development` — PASS.
- Working tree before R60 changes contained only the historical untracked
  `docs/reports/LOGOS_R33_HOSTED_BACKEND_CI_VERIFICATION.md`. It remains
  untracked and is not part of this change.
- `git fetch origin development` with `-c http.proxy=http://127.0.0.1:8080` —
  PASS.
- Fresh `origin/development` is `01509b333175b00b941a61abe7e55ea21baf1f72`;
  it matches the cached ref and is an ancestor of local HEAD — PASS.
- The R60 qualification snapshot had 20 outgoing commits before its
  documentation follow-ups. The current R61 starting chain contains 24 outgoing
  commits.
- `git diff --check origin/development...HEAD` — PASS before R60 changes.
- `scripts/check-commit` — PASS for all 24 outgoing commits.
- `git diff --check origin/development...HEAD` — PASS after the R60 commits.

The outgoing inventory before R60 was:

```text
5b75a9897fb5c4b11ab42ce5b85f9739423e721c
5e2752f3a047dec4729a006f1b302d6112b57b0c
65b50b263b0230e8041b29cdec23187c5e580aaf
4c918b347bfbb48cd456854fa69bca6404e072e1
55b4b12d7e8e8b6c55555bb1f29f79c017054379
32a07805356889ade30a8ecffe8eb60202a183cf
a545502734bfd10c0fff964029f49039d8f5fe3f
3db4f0796bbe873b503ad4af3377edd6bcca3c0a
110c85b17aed0dcb77bf710c0708e09dec01e2e2
4b93bef9b2cebe0bd3163c20e087d55361adfe67
13df8c4ea33afd5f31b81c9fffc70cb0fef39
08bc5e3547521ee492215db6b6d2df363496576f
48377ed6a9031c1d9101ca0b010b7e0a34a50eb7
ad36021a4ccf1a5070f4da682b18b5cba6386a48
788b08371976822d956225f7a34a46dd979d939c
ceefc6271ddae6d330b2be9b7db44730246f699a
f433599ec37fd0f3dc4dc8bed0d87bb00104cc41
744314e5891760d9c4023a4c2884e076aa11bacd
da16abf4020e499664c62612859c45cde4805dd6
48a2c936a9e4ef3acd2f7f3cae26c5c23973fb9c
```

The unpublished production-source scope in that chain is limited to the R57
Backend Team lookup and governance content fix, plus the existing Branch
workflow SCSS/token correction. Backend test and architecture/report files are
listed by Git; no migration, workflow or production deployment change was
made.

## Backend evidence reconciliation

R46 reported **1,972 tests / 10,528 assertions**. R59 reported **1,972 tests /
10,526 assertions**. The following facts are verified:

- `backend/tests.edn` is byte-for-byte unchanged between R46 and the current
  checkout.
- The Organization Project HTTP namespace has one net additional `t/is` in the
  later source; its focused R59 count is 659 assertions versus the earlier 658.
- No retained old full-run output identifies which conditional assertion path
  accounts for the two-assertion full-suite delta.
- R59 used the committed P016/P013C target variables and a valid disposable
  topology; an earlier attempt failed closed before test execution.

**Gate:** NOT FULLY RECONCILED. The difference is retained as an evidence-quality
item. Counts were not edited manually and no assertion was weakened.

R59's final SHA and chain metadata were corrected to record final local SHA
`48a2c936a9e4ef3acd2f7f3cae26c5c23973fb9c` and 20 outgoing commits at the
R59 cached baseline. The R60 qualification commit is `0db6111f5cc61726ce50b8c5838e08f49d9200b4`; three later metadata-only commits
complete the current R61 starting HEAD `582c78bc70b8b6acc44d8a1034562254da5152ac`.
The current chain contains 24 outgoing commits at the fresh remote SHA.

## WASM and Frontend build

**Pinned toolchain: PASS.** The local image `logos-render-wasm-build:4.0.6` was
used. It contains Rust `1.91.0` and Emscripten `4.0.6`; no version was
substituted.

Command:

```text
docker run --rm --network host -v <checkout>:/workspace \
  -w /workspace/render-wasm logos-render-wasm-build:4.0.6 \
  bash -lc 'rustup default 1.91.0; rustup target add wasm32-unknown-emscripten;
  . ./_build_env frontend; . ./_build_lock; acquire_build_lock;
  cargo build; copy_target_artifacts'
```

Result: exit 0. Generated artifacts include
`frontend/resources/public/js/render-wasm.js` and
`frontend/resources/public/js/render-wasm.wasm` (45,957,672 bytes).

Frontend application build: **PASS**, exit 0. The official build steps
`clojure -M:dev:shadow-cljs release main worker` and
`node ./scripts/build-libs.js` completed with the process-local Java 27
development wrapper that removes the unsupported Java 21 flag.

Frontend asset build: **PASS**, exit 0 via `pnpm run build:app:assets`.
`index.html`, `main.js`, `libs.js`, worker files, styles and translations were
generated. Generated outputs remain ignored and were not staged.

## Formatting and lint

- ClojureScript formatting for the five reported files: **PASS**, exit 0 with
  `cljfmt 0.16.6`. The changes are formatting-only: require ordering and
  indentation.
- JavaScript formatting: **PASS**, exit 0.
- SCSS formatting: **PASS**, exit 0.
- SCSS lint: **PASS**, exit 0.
- ClojureScript lint: **PASS**, exit 0; 8 existing warnings and 0 errors.
- SCSS token tests: **PASS**, 1 test.
- CSS distribution tests: **PASS**, 18 tests.
- `git diff --check`: **PASS**.

## Browser evidence audit

R59 used fresh disposable PostgreSQL 18 and Valkey 9, real headless Chrome, the
R57 source correction and `disable-admin-console` plus
`disable-email-verification`. The report separates visible UI actions from
direct browser-session RPC calls and backend-only historical tests. The
identity matrix is represented by direct Owner, direct Admin, direct Editor,
governance-only Owner, governance-only Admin, Direct Viewer, Owner/Admin with
Direct Viewer, ordinary Member, revoked grantee and cross-Organization outsider
scenarios. Branch creation, Review request/assignment/approval and a real
Rectangle Main Merge were completed.

**Browser gate: PASS locally.** This is independent local acceptance; it does
not qualify Hosted CI or an Admin Console-enabled licensed deployment.

## Security and licensing invariants

- Direct Project grant remains above Organization Governance.
- The backing Team is resolved from authoritative Project identity after Project
  authorization; callers cannot substitute a Team ID.
- Governance access does not grant Project administration or Main Merge.
- Main Merge still requires direct Project edit authorization.
- Revocation, cross-Organization isolation and Direct Viewer write denial remain
  fail-closed.
- P0011B/P014A destructive and identity guards remain unchanged.
- Team-derived runtime remains disabled.
- Nitrate licensing remains unresolved for Admin Console-enabled production
  behavior.

## Publication package

Before any human publication, the operator must obtain a fresh remote SHA, verify
that it is an ancestor of the final local commit, review the complete outgoing
diff, and confirm the required status checks. The agent must not push.

After publication, Hosted CI must verify the exact published SHA, the shared
Backend suite, the dedicated P0011B job, and the dedicated P014A job. The
assertion-count discrepancy must be compared with the hosted runner output. A
failed or missing job is a release blocker.

Safe integration if the remote advanced: stop, inspect the remote commits and
file changes, then create an explicit human-approved integration plan. Do not
rebase, reset, merge or overwrite automatically.

## Recommended R61 scope

1. Obtain fresh remote verification and reconcile any remote divergence.
2. Compare hosted and local runner output to close the two-assertion evidence
   item.
3. Run the exact published SHA through all required Hosted CI jobs.
4. Resolve any remaining Frontend runtime or Nitrate licensing decision with the
   CTO before production activation.

## Final classification

- **R46 Backend Qualification:** PASS — historical.
- **R59 Local Backend:** PASS — 1,972 tests, 10,526 assertions, 0 failures.
- **R59 Browser Acceptance:** PASS — local disposable runtime.
- **R60 Engineering Qualification:** **PARTIAL**.
- **Git Publication Readiness:** **CONDITIONAL GO**; fresh remote ancestry is
  verified, and human approval plus Hosted CI remain required.
- **Hosted CI for unpublished HEAD:** **PENDING**.
- **Issue #150:** **PARTIAL / NO-GO**.
- **Team-derived Runtime:** **DISABLED**.
- **Nitrate Licensing:** **UNRESOLVED**.
- **Issue #151:** **NOT STARTED**.
