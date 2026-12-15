# Official source provenance

## Selected source

- Repository: `https://github.com/penpot/penpot.git`
- Tag: `2.19.3`
- Commit: `aa12e5208136804cbf8f80870bd4f36c69bee438`
- Checkout: `/tmp/logos-penpot-reference-p0-r1/source`
- Working tree: `git status --short` is empty after build and browser verification.
- `git ls-remote` resolves `refs/tags/2.19.3` to the same commit.
- Official GitHub release 2.19.3 was published on 2026-11-18, is not a draft or prerelease, and links to the selected tag.

The tag is lightweight: the ref points straight to a commit. There is no annotated tag object for `git verify-tag`. The commit has an RSA signature with key ID `B5690EEEBB952194`. Local `git verify-commit` could not validate it because the public key is absent from the local keyring. GitHub's official commit API returned `verified=true`, `reason=valid`, with verification time `2026-11-18T11:51:31Z`.

## Required source checks

All required paths exist in the selected commit:

- `frontend/resources/images/icons/`
- `frontend/resources/images/cursors/comments.svg`
- `frontend/package.json`
- `frontend/scripts/_helpers.js`
- `manage.sh`

The Git tree contains 327 icon files and 39 cursor files. They are tracked source assets. The tag has no submodules, and these assets are not generated files or submodule contents. The frontend output contains the generated `frontend/resources/public/images/sprites/symbol/icons.svg`.

## Version metadata

The root `package.json` says `2.17.0`; the tag's `CHANGES.md` begins with 2.19.2. These files do not identify the release tag. The official GitHub 2.19.3 release record and the exact tag ref establish the selected release identity.

Machine-readable checks and signature evidence are in [source-verification.txt](../../evidence/source-verification.txt), [upstream-release.json](../../evidence/upstream-release.json), and [upstream-main-sha.txt](../../evidence/upstream-main-sha.txt).
