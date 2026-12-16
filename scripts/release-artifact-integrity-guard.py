#!/usr/bin/env python3
"""
release-artifact-integrity-guard.py — Fail-closed Release Artifact Integrity
Guard (P0-050-R1).

P0-050: consumes the accepted P0-052 Release Artifact contract and turns
untrusted classification metadata into an *actual* integrity result.

The contract module (`scripts/release-artifact-contract.py`) only validates and
normalizes metadata. It does not verify anything: a payload that declares
`classification: verified` is NOT proof of integrity. This module adds the
missing trust anchor:

  * trusted expected SHA-256 digests, supplied by the caller from a source
    independent of the artifact under verification;
  * a filesystem containment boundary (an explicitly authorized artifact root);
  * an actual SHA-256 digest computed from the artifact bytes.

Only a successful independent comparison produces an accepted integrity result.
Every failure is deterministic, machine-readable and fails closed.

This module does NOT fetch anything, does NOT change existing pinned digests
(`scripts/fetch-skia-binaries`, `render-wasm/_build_env`) and does NOT wire
itself into a production pipeline. Wiring a mandatory guard into a real
release boundary is a separate decision (see "Integration boundary" below).

Threat model (summary):

  T1  Untrusted metadata claims `verified` for a missing/tampered artifact.
  T2  Artifact content is modified after the digest was recorded.
  T3  Artifact path escapes the authorized root (traversal, absolute path,
      symlink escape).
  T4  Artifact path is not a regular readable file (directory, FIFO, device,
      missing, unreadable).
  T5  Trusted expected digest is missing or malformed, or the expected digest
      registry disagrees with itself.
  T6  Metadata is malformed, conflicting, duplicated or unsupported.
  T7  The artifact is replaced between verification and consumption.

  T7 is explicitly NOT fully mitigated: the guard verifies the file it opens
  once and reports its digest. A caller that consumes the artifact later must
  consume the same descriptor (or re-verify immediately before use). See the
  "Residual limitations" section of the specification block at the end of this
  module.

Usage (as a library):

    guard = load_module("scripts/release-artifact-integrity-guard.py")
    result = guard.verify_artifact(
        payload={"classification": "verified", "resolved_path": "a.wasm"},
        expected_digests={"a.wasm": "ab" * 32},
        artifact_root="/path/to/authorized/root",
    )

Usage (as a CLI):

    python3 scripts/release-artifact-integrity-guard.py verify \\
        --root /authorized/root \\
        --expected /path/to/expected-digests.json \\
        < payload.json
    python3 scripts/release-artifact-integrity-guard.py version
    python3 scripts/release-artifact-integrity-guard.py --help

Exit codes: 0 verified; 1 rejected (verification failure); 2 usage error.
"""

import argparse
import hashlib
import importlib.machinery
import importlib.util
import json
import os
import stat
import sys

_HERE = os.path.dirname(os.path.abspath(__file__))


def load_contract_module():
    """Load the accepted P0-052 contract module from this scripts directory.

    The contract module is the single normalization interface for release
    artifact metadata; this guard never re-implements it.
    """
    path = os.path.join(_HERE, "release-artifact-contract.py")
    loader = importlib.machinery.SourceFileLoader(
        "release_artifact_contract", path
    )
    spec = importlib.util.spec_from_loader("release_artifact_contract", loader)
    module = importlib.util.module_from_spec(spec)
    loader.exec_module(module)
    return module


contract = load_contract_module()


# --------------------------------------------------------------------------
# Guard constants
# --------------------------------------------------------------------------

GUARD_SCHEMA_VERSION = 1

INTEGRITY_DOMAIN = "release-artifact"

# Deterministic machine-readable guard error codes. Contract errors keep their
# P0-052 codes (`contract_*`) and are passed through unchanged.
ERROR_DIGEST_MISMATCH = "guard_digest_mismatch"
ERROR_MISSING_DIGEST = "guard_missing_digest"
ERROR_MALFORMED_DIGEST = "guard_malformed_digest"
ERROR_UNSUPPORTED_CLASSIFICATION = "guard_unsupported_classification"
ERROR_PATH_REJECTED = "guard_path_rejected"
ERROR_OUTSIDE_ROOT = "guard_outside_root"
ERROR_SYMLINK_ESCAPE = "guard_symlink_escape"
ERROR_NOT_REGULAR_FILE = "guard_not_regular_file"
ERROR_NOT_FOUND = "guard_not_found"
ERROR_UNREADABLE = "guard_unreadable"
ERROR_MISSING_ROOT = "guard_missing_root"
ERROR_MISSING_PATH = "guard_missing_path"
ERROR_ROOT_INVALID = "guard_root_invalid"

# The only classification for which an artifact is claimed to be verified.
VERIFIED = "verified"

# Digest format: "sha256:<64 lowercase hex chars>" or a bare 64-char hex.
_DIGEST_HEX_LEN = 64
_DIGEST_HEX = frozenset("0123456789abcdef")


# --------------------------------------------------------------------------
# Errors
# --------------------------------------------------------------------------

class GuardError(Exception):
    """A deterministic release-artifact integrity-guard error.

    Carries the documented error structure:
        {"error": {"code": str, "message": str, "field": str | None}}
    """

    def __init__(self, code, message, field=None):
        super().__init__(message)
        self.code = code
        self.message = message
        self.field = field

    def to_dict(self):
        return {
            "error": {
                "code": self.code,
                "message": self.message,
                "field": self.field,
            }
        }


# --------------------------------------------------------------------------
# Trusted expected digests
# --------------------------------------------------------------------------

def _is_lower_hex_64(text):
    return (
        len(text) == _DIGEST_HEX_LEN
        and all(ch in _DIGEST_HEX for ch in text)
    )


def parse_expected_digest(value, field):
    """Validate and canonicalize one trusted expected digest.

    Accepted forms:
      * "sha256:<64 lowercase hex chars>"
      * "<64 lowercase hex chars>"

    Returns the canonical "sha256:<hex>" form. Rejects anything else:
    missing/null, wrong type, wrong algorithm, wrong length, non-hex,
    uppercase hex, whitespace, NUL.
    """
    if value is None:
        raise GuardError(
            ERROR_MISSING_DIGEST,
            "expected digest is missing",
            field=field,
        )
    if not isinstance(value, str):
        raise GuardError(
            ERROR_MALFORMED_DIGEST,
            "expected digest must be a string",
            field=field,
        )
    if value == "" or value.strip() == "":
        raise GuardError(
            ERROR_MISSING_DIGEST,
            "expected digest is empty or whitespace-only",
            field=field,
        )
    if "\x00" in value:
        raise GuardError(
            ERROR_MALFORMED_DIGEST,
            "expected digest must not contain a NUL character",
            field=field,
        )

    if value.startswith("sha256:"):
        hex_part = value[len("sha256:"):]
    elif ":" in value:
        raise GuardError(
            ERROR_MALFORMED_DIGEST,
            "expected digest must use the sha256 algorithm",
            field=field,
        )
    else:
        hex_part = value

    if not _is_lower_hex_64(hex_part):
        raise GuardError(
            ERROR_MALFORMED_DIGEST,
            "expected digest must be 64 lowercase hex characters",
            field=field,
        )
    return "sha256:" + hex_part


def validate_expected_digests(expected):
    """Validate a trusted expected-digest mapping.

    The mapping is the caller's trusted verification input: keys are artifact
    paths (relative to the authorized root), values are digests in either the
    "sha256:<hex>" or bare-hex form. It is validated strictly and is never
    taken from the artifact's own metadata.
    """
    if expected is None:
        raise GuardError(
            ERROR_MISSING_DIGEST,
            "trusted expected digests are missing",
            field=None,
        )
    if not isinstance(expected, dict):
        raise GuardError(
            ERROR_MISSING_DIGEST,
            "trusted expected digests must be a mapping",
            field=None,
        )
    validated = {}
    for raw_key, raw_value in expected.items():
        if (
            not isinstance(raw_key, str)
            or raw_key == ""
            or raw_key.strip() == ""
        ):
            raise GuardError(
                ERROR_MALFORMED_DIGEST,
                "expected digest key must be a non-empty string",
                field=raw_key if isinstance(raw_key, str) else None,
            )
        if "\x00" in raw_key:
            raise GuardError(
                ERROR_MALFORMED_DIGEST,
                "expected digest key must not contain a NUL character",
                field=raw_key,
            )
        validated[raw_key] = parse_expected_digest(raw_value, field=raw_key)
    return validated


def lookup_expected_digest(expected, artifact_path):
    """Look up the trusted digest for a normalized artifact path.

    The lookup is exact: the caller's registry and the normalized path must
    agree character for character. A registry that only has a differently
    spelled key does not authorize the artifact.
    """
    validated = validate_expected_digests(expected)
    if artifact_path not in validated:
        raise GuardError(
            ERROR_MISSING_DIGEST,
            "no trusted expected digest for artifact path",
            field=artifact_path,
        )
    return validated[artifact_path]


# --------------------------------------------------------------------------
# Filesystem containment
# --------------------------------------------------------------------------

def _validate_root(artifact_root):
    """Establish the authorized artifact root.

    The root must be an absolute path to an existing directory. It is
    resolved with realpath so symlinks in the configured root itself are
    understood once, at the trust boundary, before any artifact is opened.
    """
    if artifact_root is None:
        raise GuardError(
            ERROR_MISSING_ROOT,
            "authorized artifact root is required",
            field=None,
        )
    if not isinstance(artifact_root, str) or artifact_root == "":
        raise GuardError(
            ERROR_ROOT_INVALID,
            "authorized artifact root must be a non-empty string",
            field="artifact_root",
        )
    if "\x00" in artifact_root:
        raise GuardError(
            ERROR_ROOT_INVALID,
            "authorized artifact root must not contain a NUL character",
            field="artifact_root",
        )
    if not os.path.isabs(artifact_root):
        raise GuardError(
            ERROR_ROOT_INVALID,
            "authorized artifact root must be an absolute path",
            field="artifact_root",
        )
    try:
        root_real = os.path.realpath(artifact_root)
        root_stat = os.stat(root_real)
    except OSError:
        raise GuardError(
            ERROR_ROOT_INVALID,
            "authorized artifact root does not exist or is not accessible",
            field="artifact_root",
        )
    if not stat.S_ISDIR(root_stat.st_mode):
        raise GuardError(
            ERROR_ROOT_INVALID,
            "authorized artifact root must be an existing directory",
            field="artifact_root",
        )
    return root_real


def _normalize_artifact_path(resolved_path):
    """Apply the containment rules to a contract-validated path.

    Rejects:
      * absolute paths (unauthorized by definition: paths are root-relative);
      * parent-directory traversal ("..") in any position;
      * empty path segments produced by duplicated separators (the contract
        already rejects empty/whitespace paths and NUL bytes).

    Returns the path as-is (never rewritten) after validation.
    """
    if resolved_path is None:
        raise GuardError(
            ERROR_MISSING_PATH,
            "artifact path is null; a missing artifact has no verifiable path",
            field="resolved_path",
        )
    if os.path.isabs(resolved_path):
        raise GuardError(
            ERROR_OUTSIDE_ROOT,
            "absolute artifact paths are not authorized",
            field="resolved_path",
        )
    parts = resolved_path.split("/")
    for part in parts:
        if part == "..":
            raise GuardError(
                ERROR_OUTSIDE_ROOT,
                "artifact path must not contain a parent-directory segment",
                field="resolved_path",
            )
    # A leading empty segment would make the path behave like an absolute
    # path in some APIs; treat it as an unauthorized absolute path too.
    if resolved_path.startswith("/"):
        raise GuardError(
            ERROR_OUTSIDE_ROOT,
            "absolute artifact paths are not authorized",
            field="resolved_path",
        )
    if any(part == "" for part in parts):
        raise GuardError(
            ERROR_PATH_REJECTED,
            "artifact path must not contain empty segments",
            field="resolved_path",
        )
    return resolved_path


def _path_uses_symlink(root_real, relative_path):
    """Return True when any component of the path is a symlink.

    Walks the components from the root so a symlinked intermediate directory
    or a symlinked final component is detected, not just a single islink()
    on the full path (which follows the earlier symlinks).
    """
    current = root_real
    for part in relative_path.split("/"):
        current = os.path.join(current, part)
        try:
            if os.path.islink(current):
                return True
        except OSError:
            return False
    return False


def _contained_real_path(root_real, relative_path):
    """Resolve the artifact path and prove it stays inside the root.

    Every symlink along the path is resolved. A path that resolves outside the
    authorized root (including via a symlink at any component) is rejected with
    a distinct symlink-escape code when a symlink was involved.
    """
    candidate = os.path.join(root_real, relative_path)
    uses_symlink = _path_uses_symlink(root_real, relative_path)

    try:
        candidate_real = os.path.realpath(candidate)
    except OSError:
        raise GuardError(
            ERROR_UNREADABLE,
            "artifact path could not be resolved",
            field="resolved_path",
        )

    if candidate_real == root_real:
        # The path resolves to the root directory itself, not an artifact.
        raise GuardError(
            ERROR_NOT_REGULAR_FILE,
            "artifact path resolves to the authorized root, "
            "not a regular file",
            field="resolved_path",
        )

    root_prefix = root_real + os.sep
    if not candidate_real.startswith(root_prefix):
        if uses_symlink:
            raise GuardError(
                ERROR_SYMLINK_ESCAPE,
                "artifact symlink resolves outside the authorized root",
                field="resolved_path",
            )
        raise GuardError(
            ERROR_OUTSIDE_ROOT,
            "artifact path resolves outside the authorized root",
            field="resolved_path",
        )
    return candidate_real


# --------------------------------------------------------------------------
# Actual digest computation
# --------------------------------------------------------------------------

def compute_sha256(path):
    """Compute the actual SHA-256 digest of a regular file.

    The type is checked with lstat() BEFORE opening: opening a FIFO blocks
    until a writer appears, so a non-regular file must be rejected without
    ever being opened. The file is then opened with O_RDONLY | O_NOFOLLOW |
    O_NONBLOCK and re-checked with fstat() on the descriptor, so the bytes
    hashed are the bytes of the inode that passed the regular-file check.

    Returns the canonical "sha256:<hex>" form.
    """
    try:
        lstat_result = os.lstat(path)
    except OSError:
        raise GuardError(
            ERROR_UNREADABLE,
            "artifact metadata could not be read",
            field="resolved_path",
        )
    if not stat.S_ISREG(lstat_result.st_mode):
        raise GuardError(
            ERROR_NOT_REGULAR_FILE,
            "artifact is not a regular file",
            field="resolved_path",
        )

    flags = os.O_RDONLY
    if hasattr(os, "O_NOFOLLOW"):
        flags |= os.O_NOFOLLOW
    if hasattr(os, "O_NONBLOCK"):
        flags |= os.O_NONBLOCK
    try:
        fd = os.open(path, flags)
    except OSError:
        raise GuardError(
            ERROR_UNREADABLE,
            "artifact could not be opened for reading",
            field="resolved_path",
        )
    try:
        try:
            st = os.fstat(fd)
        except OSError:
            raise GuardError(
                ERROR_UNREADABLE,
                "artifact metadata could not be read",
                field="resolved_path",
            )
        if not stat.S_ISREG(st.st_mode):
            raise GuardError(
                ERROR_NOT_REGULAR_FILE,
                "artifact is not a regular file",
                field="resolved_path",
            )
        digest = hashlib.sha256()
        try:
            while True:
                chunk = os.read(fd, 1024 * 1024)
                if not chunk:
                    break
                digest.update(chunk)
        except OSError:
            raise GuardError(
                ERROR_UNREADABLE,
                "artifact could not be read",
                field="resolved_path",
            )
        return "sha256:" + digest.hexdigest()
    finally:
        os.close(fd)


# --------------------------------------------------------------------------
# Verification result
# --------------------------------------------------------------------------

class VerifiedArtifact:
    """An artifact that passed independent integrity verification.

    Immutable. Represents an ACCEPTED integrity result: the contract payload
    normalized cleanly, the path is contained in the authorized root, the
    file was a readable regular file, and its actual SHA-256 matched the
    caller's trusted expected digest.
    """

    __slots__ = (
        "_classification",
        "_resolved_path",
        "_digest",
        "_expected_digest",
        "_artifact_root",
    )

    def __init__(
        self,
        classification,
        resolved_path,
        digest,
        expected_digest,
        artifact_root,
    ):
        object.__setattr__(self, "_classification", classification)
        object.__setattr__(self, "_resolved_path", resolved_path)
        object.__setattr__(self, "_digest", digest)
        object.__setattr__(self, "_expected_digest", expected_digest)
        object.__setattr__(self, "_artifact_root", artifact_root)

    def __setattr__(self, name, value):
        raise AttributeError("VerifiedArtifact is immutable")

    @property
    def classification(self):
        return self._classification

    @property
    def resolved_path(self):
        return self._resolved_path

    @property
    def digest(self):
        return self._digest

    @property
    def expected_digest(self):
        return self._expected_digest

    @property
    def artifact_root(self):
        return self._artifact_root

    @property
    def integrity(self):
        """The accepted integrity result as a plain mapping."""
        return {
            "classification": self._classification,
            "resolved_path": self._resolved_path,
            "digest": self._digest,
            "expected_digest": self._expected_digest,
            "artifact_root": self._artifact_root,
        }

    def to_dict(self):
        return {
            "domain": INTEGRITY_DOMAIN,
            "guard_version": GUARD_SCHEMA_VERSION,
            "status": "verified",
            **self.integrity,
        }

    def __repr__(self):
        return (
            "VerifiedArtifact(classification=%r, resolved_path=%r, digest=%r)"
            % (self._classification, self._resolved_path, self._digest)
        )


# --------------------------------------------------------------------------
# Public verification entry points
# --------------------------------------------------------------------------

def verify_artifact(payload, expected_digests, artifact_root):
    """Verify one release artifact end-to-end.

    Inputs:
      payload           untrusted metadata mapping (canonical or legacy
                        fields); parsed through the P0-052 strict boundary.
      expected_digests  trusted mapping of path -> expected digest, from a
                        source independent of the payload.
      artifact_root     authorized root directory for artifact paths.

    Returns a VerifiedArtifact, or raises GuardError/ContractError. Failures
    never downgrade to a warning-only success.
    """
    # 1. Contract boundary (P0-052 strict normalization, no second layer).
    try:
        artifact = contract.normalize_strict(payload)
    except contract.ContractError as exc:
        raise GuardError(exc.code, exc.message, field=exc.field)

    # 2. Only `verified` claims reach verification; the others are not
    #    verifiable artifacts and must not produce an accepted result.
    if artifact.classification != VERIFIED:
        raise GuardError(
            ERROR_UNSUPPORTED_CLASSIFICATION,
            "artifact classification %r can not be accepted as verified"
            % (artifact.classification,),
            field="classification",
        )

    # 3. Filesystem containment.
    root_real = _validate_root(artifact_root)
    relative_path = _normalize_artifact_path(artifact.resolved_path)
    candidate_real = _contained_real_path(root_real, relative_path)

    # 4. Trusted expected digest (independent of the artifact metadata).
    expected = lookup_expected_digest(expected_digests, artifact.resolved_path)

    # 5. Actual digest after the file exists and is a regular file.
    if not os.path.exists(candidate_real):
        raise GuardError(
            ERROR_NOT_FOUND,
            "artifact does not exist under the authorized root",
            field="resolved_path",
        )
    actual = compute_sha256(candidate_real)

    # 6. Independent comparison.
    if actual != expected:
        raise GuardError(
            ERROR_DIGEST_MISMATCH,
            "artifact digest does not match the trusted expected digest",
            field="resolved_path",
        )

    return VerifiedArtifact(
        classification=artifact.classification,
        resolved_path=artifact.resolved_path,
        digest=actual,
        expected_digest=expected,
        artifact_root=root_real,
    )


def verify_payload_json(payload_text, expected_digests, artifact_root):
    """Verify a JSON payload text through the strict parse boundary."""
    try:
        payload = contract.parse_json(payload_text)
    except contract.ContractError as exc:
        raise GuardError(exc.code, exc.message, field=exc.field)
    return verify_artifact(payload, expected_digests, artifact_root)


# --------------------------------------------------------------------------
# CLI
# --------------------------------------------------------------------------

def _load_expected_file(path):
    """Load the trusted expected-digest registry from a JSON file.

    The registry file is trusted input supplied by the caller (a separate
    file, not the artifact payload). Unknown top-level shapes fail closed.
    """
    try:
        with open(path, "r", encoding="utf-8") as handle:
            text = handle.read()
    except OSError:
        raise GuardError(
            ERROR_MISSING_DIGEST,
            "trusted expected digest file could not be read",
            field="expected",
        )
    try:
        data = json.loads(text)
    except ValueError:
        raise GuardError(
            ERROR_MALFORMED_DIGEST,
            "trusted expected digest file is not valid JSON",
            field="expected",
        )
    return validate_expected_digests(data)


def _emit(obj):
    sys.stdout.write(json.dumps(obj, sort_keys=True, allow_nan=False))
    sys.stdout.write("\n")


def _build_parser():
    parser = argparse.ArgumentParser(
        prog="release-artifact-integrity-guard.py",
        description="Fail-closed Release Artifact Integrity Guard (P0-050).",
    )
    subparsers = parser.add_subparsers(dest="command")

    verify_parser = subparsers.add_parser(
        "verify",
        help="verify a release artifact payload read from stdin",
    )
    verify_parser.add_argument(
        "--root",
        required=True,
        help="authorized artifact root directory",
    )
    verify_parser.add_argument(
        "--expected",
        required=True,
        help="path to the trusted expected-digest JSON registry",
    )
    verify_parser.add_argument(
        "--output",
        choices=("json",),
        default="json",
        help="output format (json only)",
    )

    subparsers.add_parser("version", help="print the guard schema version")
    return parser


def main(argv):
    parser = _build_parser()
    try:
        args = parser.parse_args(argv[1:])
    except SystemExit as exc:
        # argparse exits 2 on usage errors; keep that convention.
        if exc.code == 0:
            return 0
        return 2

    if args.command is None:
        parser.print_usage(sys.stderr)
        return 2
    if args.command == "version":
        _emit(
            {
                "guard_version": GUARD_SCHEMA_VERSION,
                "contract_version": contract.contract_version(),
            }
        )
        return 0
    if args.command == "verify":
        try:
            expected = _load_expected_file(args.expected)
            result = verify_payload_json(
                sys.stdin.read(), expected, args.root
            )
            _emit(result.to_dict())
            return 0
        except GuardError as exc:
            _emit(exc.to_dict())
            return 1
    parser.print_usage(sys.stderr)
    return 2


# --------------------------------------------------------------------------
# Guard specification
# --------------------------------------------------------------------------
#
# Release Artifact Integrity Guard — v1 specification
#
# Contract boundary
#   Metadata is parsed and normalized exclusively through the accepted P0-052
#   contract module (`release-artifact-contract.py`): `normalize_strict` and
#   `parse_json`. Duplicate JSON keys, unknown fields, conflicting aliases,
#   missing fields, malformed values, invalid path values and unsupported
#   classifications are rejected with their P0-052 error codes; the guard
#   wraps them in its own deterministic error structure without changing the
#   code or message. There is no second, incompatible normalization layer.
#
# Trusted verification inputs
#   The caller supplies a mapping of artifact path -> expected SHA-256 digest.
#   That mapping is TRUSTED input: it must come from a source independent of
#   the artifact under verification (a checked-in registry, a signed release
#   record, a digest supplied out of band). A digest found only in the
#   artifact's own metadata is never authoritative and is never consulted.
#   Expected digests are validated strictly: "sha256:<64 lowercase hex>" or a
#   bare 64-char lowercase hex string; anything else is rejected. Expected
#   digest values are compared after canonicalization, so the two forms of
#   the same digest are equivalent.
#
#   The lookup is exact and root-relative: the normalized `resolved_path`
#   must be a key of the registry. No basename-only or case-insensitive
#   fallback exists.
#
# Filesystem containment
#   * `artifact_root` must be an absolute path to an existing directory; it is
#     resolved once with realpath at the trust boundary.
#   * `resolved_path` must be relative (absolute paths are rejected), must not
#     contain a `..` segment, and must not contain empty segments.
#   * The candidate path is resolved with realpath; its resolved form must
#     stay under `artifact_root + os.sep`. A symlink that resolves outside
#     the root is rejected as a symlink escape.
#   * The artifact must exist and be a regular file. Directories, FIFOs,
#     sockets and device nodes are rejected by the fstat check on the opened
#     descriptor.
#   * The file is opened with O_RDONLY | O_NOFOLLOW (where available) and
#     hashed through that single descriptor.
#
# Actual integrity verification
#   The SHA-256 digest is computed from the artifact bytes. It is compared
#   with the trusted expected digest. Only an exact match produces a
#   VerifiedArtifact (status "verified"). A mismatch is a hard failure
#   (`guard_digest_mismatch`).
#
# Fail-closed behavior
#   Every rejection is a GuardError with a deterministic structure
#   {"error": {"code": str, "message": str, "field": str | null}}. The CLI
#   prints that structure and exits nonzero (1). There is no warning-only
#   path: a payload declaring `classification: verified` is not proof of
#   integrity, and a non-`verified` classification is never accepted as a
#   verified artifact.
#
# Error codes
#   guard_digest_mismatch          actual digest differs from expected
#   guard_missing_digest           trusted expected digest missing
#   guard_malformed_digest         trusted expected digest malformed
#   guard_unsupported_classification  classification is not `verified`
#   guard_path_rejected            path has empty segments
#   guard_outside_root             absolute path or `..` escape
#   guard_symlink_escape           symlink resolves outside the root
#   guard_not_regular_file         directory/FIFO/socket/device or the root
#   guard_not_found                artifact does not exist
#   guard_unreadable               artifact exists but cannot be read
#   guard_missing_root             artifact root not supplied
#   guard_missing_path             resolved_path is null
#   guard_root_invalid             root is not an absolute existing directory
#   contract_*                     passed through from the P0-052 contract
#
# Integration boundary
#   This guard is NOT wired into a production pipeline by P0-050-R1. The
#   existing pinned digests (`scripts/fetch-skia-binaries` and
#   `render-wasm/_build_env`) are unchanged and untouched. Wiring a mandatory
#   guard into a real release/consumption boundary requires a separate review
#   and acceptance decision; no deployed consumer of the P0-052 contract was
#   found, so no integration is claimed.
#
# Residual limitations (documented, not claimed as mitigated)
#   * Verification-to-consumption race (T7): the guard hashes the file once.
#     If the caller consumes the path later rather than the verified bytes,
#     an attacker able to replace the file in between is not detected. A
#     caller should consume the opened descriptor or re-verify immediately
#     before use.
#   * No TOCTOU-free descriptor hand-off: the guard returns a digest/metadata
#     result, not an open file descriptor.
#   * Symlink targets are resolved and compared; the guard does not treat a
#     symlink inside the root as untrusted per se, only its resolved target.
#   * The authorized root itself is trusted; if the root is writable by an
#     attacker this guard does not prevent that.
#   * The expected-digest registry is trusted input; its own integrity is the
#     caller's responsibility.
#   * No signature verification, transparency log, or network provenance is
#     performed. SHA-256 equality with a trusted digest is the only proof.
#   * No production integration, no mandatory enforcement, no CI wiring.

if __name__ == "__main__":
    sys.exit(main(sys.argv))
