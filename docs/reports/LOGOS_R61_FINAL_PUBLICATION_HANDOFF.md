# LOGOS R61 — Final Publication Handoff

**Date:** 2026-12-22
**Branch:** `development`
**R61 starting/current qualification HEAD:** `582c78bc70b8b6acc44d8a1034562254da5152ac`
**Fresh remote `origin/development`:** `01509b333175b00b941a61abe7e55ea21baf1f72`
**Remote verification time:** 2026-12-22T21:08:51+03:30

## Status

**R61 Publication Handoff: COMPLETE.** Local history, source applicability,
build evidence, security boundaries and the committed Hosted CI topology were
reviewed. The two-assertion Backend count difference remains explicitly
**UNRESOLVED** because the older full-run output is not retained.

**Git Publication Readiness: CONDITIONALLY READY FOR HUMAN APPROVAL.** This is a
recommendation only. No push is authorized. Hosted CI for the unpublished HEAD
is **PENDING**.

## Git verification

- Repository identity: `/home/navidrezadoost/Documents/Github/logos-development-canonical`,
  remote `https://github.com/navidrezadoost/Logos.git`.
- Branch: `development` — PASS.
- Current HEAD: `582c78bc70b8b6acc44d8a1034562254da5152ac` — PASS.
- Fresh remote fetch through `http://127.0.0.1:8080` — PASS.
- `origin/development` is an ancestor of local HEAD — PASS.
- Working tree: only the historical untracked
  `docs/reports/LOGOS_R33_HOSTED_BACKEND_CI_VERIFICATION.md`; it was preserved
  and is not staged.
- Outgoing count before this report: 24 commits — PASS.
- `git diff --check origin/development...HEAD` — PASS.
- `scripts/check-commit` — PASS for all 24 outgoing commits.

The verified outgoing SHA order is:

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
0db6111f5cc61726ce50b8c5838e08f49d9200b4
60b8a4efe0974ca554f9b4e7fdf30dbb5c9f5642
b5b45f601edfb51991b1c1c3e731ef181f044b03
582c78bc70b8b6acc44d8a1034562254da5152ac
```

### R60 metadata reconciliation

The apparent SHA conflict is explained by valid follow-up commits:

- R60 qualification began from `48a2c936a9e4ef3acd2f7f3cae26c5c23973fb9c`.
- The executable qualification commit was `0db6111f5cc61726ce50b8c5838e08f49d9200b4`.
- `60b8a4efe0974ca554f9b4e7fdf30dbb5c9f5642` refreshed remote evidence.
- `b5b45f601edfb51991b1c1c3e731ef181f044b03` finalized SHA metadata.
- `582c78bc70b8b6acc44d8a1034562254da5152ac` corrected the final R60 metadata.
- Therefore `582c…` is the current R61 starting HEAD and the verified chain has
  24 outgoing commits before the R61 handoff commit.

The R61 report commit itself will add one further documentation commit; that
future SHA is not claimed here.

## Final source inventory

The complete unpublished source inventory was reviewed against fresh
`origin/development`:

- **Backend production:**
  `backend/src/app/rpc/commands/files_create.clj` and
  `backend/src/app/rpc/commands/teams.clj` (R57 authorization and backing-Team
  lookup changes).
- **Backend tests:**
  `backend/test/backend_tests/rpc_organization_project_http_test.clj`.
- **Frontend production:**
  `frontend/src/app/main/ui/workspace/branches.scss` and five R60
  ClojureScript files whose changes are formatter-only.
- **Frontend test/config:**
  `frontend/scripts/tests/scss-tokens.test.mjs`.
- **Architecture/security evidence:** R42–R60 reports and the R43/R44 security
  matrices.
- **No changes found:** database migrations, `.github/workflows/` files,
  generated assets, secrets or unexpected local artifacts.

The path diff from the R60 qualification commit `0db6111…` to the current HEAD
contains only `docs/reports/LOGOS_R60_BUILD_AND_PUBLICATION_READINESS.md`.
Thus the tested executable source tree is identical to the current executable
source tree; the later R60 commits are documentation-only.

## Local qualification evidence

The following evidence is reported from R59/R60 executions and is not presented
as a fresh Hosted CI result:

- Shared Backend disposable suite, with P0011B and P014A excluded as committed:
  **1,972 tests, 10,526 assertions, 0 failures, exit 0**.
- P0011B PostgreSQL 18 / Valkey DB 14: **4 tests, 81 assertions, 0 failures**.
- P014A HTTP PostgreSQL 18 / Valkey DB 15: **48 tests, 659 assertions, 0 failures**.
- Focused Branch Review: **5 tests, 80 assertions**.
- Native standalone compatibility: **17 tests, 120 assertions**.
- Permission precedence: **10 tests, 51 assertions**.
- WASM build with `logos-render-wasm-build:4.0.6`, Rust 1.91.0 and Emscripten
  4.0.6: **PASS**, exit 0; `render-wasm.wasm` is 45,957,672 bytes.
- Frontend application and asset builds: **PASS**, exit 0.
- ClojureScript, JavaScript and SCSS formatting: **PASS**.
- SCSS lint, CSS distribution tests and token tests: **PASS**.
- ClojureScript lint: **PASS**, 8 warnings and 0 errors.
- `git diff --check`: **PASS**.

### Assertion-count reconciliation

R46 recorded **1,972 tests / 10,528 assertions**. R59 recorded **1,972 /
10,526**. `backend/tests.edn` is byte-for-byte unchanged. The HTTP namespace
has one net additional `t/is` in the later source (574 to 575 static forms),
and its focused result is 659 versus 658 earlier. No retained full-run output
can identify the exact two-assertion path difference. The classification is
**UNRESOLVED**, with no assertion edits or coverage suppression.

## Browser evidence classification

R59 used a fresh disposable PostgreSQL 18 / Valkey 9 runtime and headless
Chrome. Evidence is classified as follows:

| Identity or flow | Evidence type | Result |
|---|---|---|
| Direct Owner | Visible UI plus authenticated RPC | PASS locally |
| Direct Admin | Visible UI plus authenticated RPC | PASS locally |
| Direct Editor | Authenticated browser-session RPC matrix | PASS locally; visible editor controls not separately proven |
| Governance-only Owner | Authenticated browser-session RPC matrix | PASS locally; visible content control not separately proven |
| Governance-only Admin | Visible UI/RPC flow and focused HTTP coverage | PASS locally |
| Direct Viewer | Authenticated browser-session RPC matrix | Read/write boundaries PASS locally |
| Owner/Admin with Direct Viewer | Authenticated browser-session RPC matrix | Read allowed, write denied PASS locally |
| Ordinary Organization Member | Authenticated browser-session RPC matrix | Denied PASS locally |
| Revoked grantee | Authenticated browser-session RPC matrix | Denied PASS locally |
| Cross-Organization outsider | Authenticated browser-session RPC matrix | Denied PASS locally |
| Branch creation, review and Main Merge | Visible UI interaction plus backend checks | PASS locally |

Direct browser-session RPC is not reclassified as visible UI control coverage.
This is an evidence classification limitation, not a demonstrated authorization
failure.

## Security and licensing review

The current contract remains **Direct Project Grant > Organization Governance >
gated Team fallback**. Direct Viewer remains read-only. Governance access does
not create Project grants or Project administration. Main Merge requires direct
Project edit authority. Backing-Team lookup uses authoritative Project identity;
no implicit Team membership or Project grant is created. Revoked users and
cross-Organization outsiders fail closed. Native standalone compatibility and
R15/R16/R24/R30 protections remain unchanged. Team-derived Project runtime
remains disabled.

Independent local development mode remains separate from Admin Console-enabled
licensed production mode. Nitrate licensing is unresolved without valid service
qualification.

## Hosted CI handoff checklist

The committed workflow `.github/workflows/tests-backend.yml` has three actual
jobs:

1. **Backend Tests** (`test-backend`): PostgreSQL 17, Valkey 9; skips only the
   P0011B disposable and P014A HTTP namespaces.
2. **Backend P0011B Disposable Authorization** (`test-p0011b-disposable`):
   PostgreSQL 18, Valkey DB 14, explicit disposable identity and opt-in.
3. **Backend P014A Isolated HTTP** (`test-p014a-http`): PostgreSQL 18, Valkey
   DB 15, explicit disposable identity, opt-in and HTTP port 34530.

The workflow pushes on `development` and pull requests, uses the pinned
`penpotapp/devenv` digest, and retains fail-closed identity guards. After any
human-authorized publication, verify the exact published SHA, run URL, attempt,
all three job conclusions, test/assertion totals, no skipped or canceled required
job, database/Valkey identity evidence, and aggregate workflow result. Hosted
success must never be inferred from local evidence.

## Publication package and remaining blockers

A human operator must perform the final fetch, ancestry check and normal
fast-forward push. The following remain blockers or gates:

- Hosted CI has not run against the unpublished chain.
- The two-assertion full-suite discrepancy remains unresolved.
- Browser visible-control evidence is narrower than browser-session RPC evidence
  for several identities.
- Issue #150 remains **PARTIAL / NO-GO**.
- Nitrate licensing remains unresolved.
- Issue #151 has not started.

Recommended R62 scope: obtain Hosted CI evidence for the exact published SHA,
compare hosted assertion totals with the local 1,972-test baseline, and close
the two-assertion evidence gap from retained runner output without changing
security contracts.

## Final classification

- **R59 Backend Qualification:** PASS — local.
- **R59 Browser Acceptance:** PASS — reported local.
- **R60 WASM and Frontend Build:** PASS — reported local.
- **R61 Publication Handoff:** COMPLETE.
- **Git Publication Readiness:** CONDITIONALLY READY FOR HUMAN APPROVAL.
- **Hosted CI for unpublished HEAD:** PENDING.
- **Team-derived Runtime:** DISABLED.
- **Nitrate Licensing:** UNRESOLVED.
- **Issue #150:** PARTIAL / NO-GO.
- **Issue #151:** NOT STARTED.
