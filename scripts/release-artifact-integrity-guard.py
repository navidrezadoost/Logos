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
  T8  An intermediate directory on the path is replaced between the
      containment check and the open (P0-050-R2, CR-G02).
  T9  Malformed Unicode / undecodable registry input (P0-050-R2, CR-G03).

  T8 is addressed by anchoring the walk on a descriptor for the authorized
  root and opening each component relative to the previous descriptor with
  O_NOFOLLOW. A directory replaced after the check cannot redirect the open:
  the descriptor for that directory is already open and the next step uses
  it, not a fresh path lookup. This is NOT a claim of complete TOCTOU
  protection: it protects the verification walk itself, not a consumer that
  reopens the path later.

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
import errno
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
ERROR_UNSUPPORTED_PLATFORM = "guard_unsupported_platform"
ERROR_INVALID_PATH_ENCODING = "guard_invalid_path_encoding"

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
# Unicode / encoding safety (CR-G03)
# --------------------------------------------------------------------------

def _has_surrogate(text):
    """Return True when a string contains a lone surrogate code point.

    A JSON text can smuggle a lone surrogate escape (for example "a\\ud800b")
    into a Python string. Such a string is not encodable to UTF-8, so a later
    os.stat()/os.open() call would raise UnicodeEncodeError and escape as an
    uncontrolled traceback. Rejecting it up-front keeps the failure
    deterministic and machine-readable.
    """
    return any(0xD800 <= ord(ch) <= 0xDFFF for ch in text)


def _reject_surrogates(text, field):
    """Fail closed when a path or key contains a lone surrogate."""
    if _has_surrogate(text):
        raise GuardError(
            ERROR_INVALID_PATH_ENCODING,
            "path contains a lone surrogate and cannot be encoded",
            field=field,
        )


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
        _reject_surrogates(raw_key, raw_key)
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
    _reject_surrogates(artifact_root, "artifact_root")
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
    _reject_surrogates(resolved_path, "resolved_path")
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


# --------------------------------------------------------------------------
# Descriptor-anchored containment (CR-G02)
# --------------------------------------------------------------------------
#
# The previous implementation resolved the candidate path with realpath() and
# then opened it by path. A mutable intermediate directory could be replaced
# between the containment decision and the open, so the file actually hashed
# was not necessarily the file that was checked. O_NOFOLLOW on the final
# component does not protect intermediate components.
#
# The strategy below anchors the whole walk on a descriptor for the authorized
# root and opens each path component relative to the previous descriptor with
# O_NOFOLLOW. No component is ever re-resolved by path after the walk starts,
# so replacing a directory cannot redirect the walk: the descriptor for that
# directory has already been opened and the next step uses it.

# Conservative policy (allowed by the remediation): a symlink anywhere on the
# artifact path is rejected outright. A path component that is a symlink is
# reported as a symlink escape even when it would resolve inside the root.
# This avoids having to re-validate a symlink target after resolution.
_REQUIRED_FS_PRIMITIVES = (
    "O_DIRECTORY",
    "O_NOFOLLOW",
)

# CR-G04: the platform-dependent flags are NOT evaluated at import time. On a
# platform missing `os.O_DIRECTORY` or `os.O_NOFOLLOW`, a module-level
# expression such as `_DIR_FLAGS = os.O_RDONLY | os.O_DIRECTORY | ...` would
# raise AttributeError while the module is being imported, before
# `_require_supported_platform()` could run. The module must stay importable
# on such a platform; verification then fails closed with
# `guard_unsupported_platform`. The flags are built by
# `_build_platform_fs_flags()` only after the capability check has passed, and
# a mandatory primitive is never replaced by a zero-valued flag.


def _build_platform_fs_flags():
    """Build the open(2) flags for the walk from the validated primitives.

    Called only after `_require_supported_platform()` has confirmed that
    O_DIRECTORY, O_NOFOLLOW and directory-relative open are available. The
    optional flags (O_CLOEXEC, O_NONBLOCK) may be absent and default to 0;
    the mandatory ones are read directly from `os` so a missing attribute
    raises instead of silently degrading. A mandatory flag is never replaced
    by a zero value: zero is a valid flag value and would turn O_NOFOLLOW or
    O_DIRECTORY into "follow symlinks" / "no directory check".
    """
    dir_flags = (
        os.O_RDONLY
        | os.O_DIRECTORY
        | os.O_NOFOLLOW
        | getattr(os, "O_CLOEXEC", 0)
    )
    file_flags = (
        os.O_RDONLY
        | os.O_NOFOLLOW
        | getattr(os, "O_NONBLOCK", 0)
        | getattr(os, "O_CLOEXEC", 0)
    )
    return (dir_flags, file_flags)


def _require_supported_platform():
    """Fail closed when the platform lacks the primitives used here.

    Directory-relative open, O_DIRECTORY and O_NOFOLLOW are required. If any
    is missing, containment cannot be guaranteed, so verification refuses to
    run rather than silently falling back to a path-based check. The open
    flag primitives used by `_build_platform_fs_flags()` are checked in the
    same place, so a platform that lacks one fails with a deterministic
    `guard_unsupported_platform` instead of an AttributeError mid-walk.

    Returns the validated (directory_flags, file_flags) pair.
    """
    missing = [
        name for name in _REQUIRED_FS_PRIMITIVES if not hasattr(os, name)
    ]
    if missing:
        raise GuardError(
            ERROR_UNSUPPORTED_PLATFORM,
            "platform lacks required filesystem primitives: %s"
            % (", ".join(missing),),
            field=None,
        )
    dir_fd_supported = getattr(os, "supports_dir_fd", None)
    if not dir_fd_supported or os.open not in dir_fd_supported:
        raise GuardError(
            ERROR_UNSUPPORTED_PLATFORM,
            "platform lacks directory-relative open (dir_fd support)",
            field=None,
        )
    if not hasattr(os, "O_RDONLY"):
        raise GuardError(
            ERROR_UNSUPPORTED_PLATFORM,
            "platform lacks required filesystem primitives: O_RDONLY",
            field=None,
        )
    return _build_platform_fs_flags()


def _open_root_directory(root_real, dir_flags):
    """Open the authorized root as a directory descriptor.

    The root descriptor is the anchor for the entire walk. It is opened with
    O_DIRECTORY | O_NOFOLLOW so the root itself cannot be a symlink at the
    moment of the walk (the configured root is realpath-resolved once, at the
    trust boundary, before this call). `dir_flags` comes from
    `_require_supported_platform()`.
    """
    try:
        return os.open(root_real, dir_flags)
    except FileNotFoundError:
        raise GuardError(
            ERROR_ROOT_INVALID,
            "authorized artifact root does not exist",
            field="artifact_root",
        )
    except NotADirectoryError:
        raise GuardError(
            ERROR_ROOT_INVALID,
            "authorized artifact root is not a directory",
            field="artifact_root",
        )
    except OSError as exc:
        # ELOOP / ENOTDIR on a symlinked root, or a permission failure.
        if getattr(exc, "errno", None) == errno.ELOOP:
            raise GuardError(
                ERROR_ROOT_INVALID,
                "authorized artifact root is a symlink",
                field="artifact_root",
            )
        raise GuardError(
            ERROR_ROOT_INVALID,
            "authorized artifact root could not be opened",
            field="artifact_root",
        )


def _open_artifact_fd(root_fd, relative_path, dir_flags, file_flags):
    """Walk relative_path from root_fd and return an open artifact descriptor.

    Each intermediate component is opened relative to the current directory
    descriptor with O_DIRECTORY | O_NOFOLLOW. A symlink at any component is
    refused by O_NOFOLLOW and reported as a symlink escape. The final
    component is opened with O_RDONLY | O_NOFOLLOW | O_NONBLOCK so the bytes
    hashed belong to the inode that passed the O_NOFOLLOW open, not to a path
    resolved separately.

    Returns the open artifact descriptor (already fstat-checked as a regular
    file). The caller owns fd. `dir_flags` and `file_flags` come from
    `_require_supported_platform()`; the walk never builds its own fallback.
    """
    parts = relative_path.split("/")
    current_fd = root_fd
    opened_dirs = []
    try:
        for part in parts[:-1]:
            try:
                next_fd = os.open(part, dir_flags, dir_fd=current_fd)
            except FileNotFoundError:
                raise GuardError(
                    ERROR_NOT_FOUND,
                    "artifact path component does not exist",
                    field="resolved_path",
                )
            except OSError as exc:
                raise _classify_component_error(exc, current_fd, part)
            opened_dirs.append(next_fd)
            current_fd = next_fd

        try:
            fd = os.open(parts[-1], file_flags, dir_fd=current_fd)
        except FileNotFoundError:
            raise GuardError(
                ERROR_NOT_FOUND,
                "artifact does not exist under the authorized root",
                field="resolved_path",
            )
        except OSError as exc:
            raise _classify_component_error(exc, current_fd, parts[-1])

        try:
            st = os.fstat(fd)
        except OSError:
            os.close(fd)
            raise GuardError(
                ERROR_UNREADABLE,
                "artifact metadata could not be read",
                field="resolved_path",
            )
        if not stat.S_ISREG(st.st_mode):
            os.close(fd)
            raise GuardError(
                ERROR_NOT_REGULAR_FILE,
                "artifact is not a regular file",
                field="resolved_path",
            )
        return fd
    finally:
        for dir_fd in opened_dirs:
            try:
                os.close(dir_fd)
            except OSError:
                pass


def _classify_component_error(exc, dir_fd, name):
    """Map an openat failure on one path component to a GuardError.

    Linux reports ENOTDIR (not ELOOP) when O_DIRECTORY | O_NOFOLLOW meets a
    symlink or a non-directory. To keep the failure classification
    deterministic, the component is probed with an lstat-equivalent call on
    the same directory descriptor: a symlink is reported as a symlink escape,
    a non-directory as a non-regular file. EACCES/EPERM means the component
    cannot be traversed. All are deterministic rejections.
    """
    code = getattr(exc, "errno", None)
    if code in (errno.ENOTDIR, errno.ELOOP):
        try:
            st = os.stat(name, dir_fd=dir_fd, follow_symlinks=False)
        except OSError:
            st = None
        if st is not None and stat.S_ISLNK(st.st_mode):
            return GuardError(
                ERROR_SYMLINK_ESCAPE,
                "artifact path component is a symlink",
                field="resolved_path",
            )
        if code == errno.ELOOP:
            return GuardError(
                ERROR_SYMLINK_ESCAPE,
                "artifact path component is a symlink",
                field="resolved_path",
            )
        return GuardError(
            ERROR_NOT_REGULAR_FILE,
            "artifact path component is not a directory",
            field="resolved_path",
        )
    if code in (errno.EACCES, errno.EPERM):
        return GuardError(
            ERROR_UNREADABLE,
            "artifact path component is not accessible",
            field="resolved_path",
        )
    return GuardError(
        ERROR_UNREADABLE,
        "artifact path component could not be opened",
        field="resolved_path",
    )


# --------------------------------------------------------------------------
# Actual digest computation
# --------------------------------------------------------------------------

def sha256_fd(fd):
    """Compute the SHA-256 digest of an already-open artifact descriptor.

    CR-G02: the digest is computed from the descriptor returned by
    `_open_artifact_fd`, not from a path opened a second time. The bytes
    hashed are the bytes of the inode that was reached by the anchored,
    no-follow walk. The caller keeps ownership of the descriptor.

    Hashes the same descriptor the caller will consume. The descriptor is
    sought to its start first, and its regular-file mode is re-checked here
    so the invariant holds even if a caller passes an arbitrary descriptor.

    Returns the canonical "sha256:<hex>" form.
    """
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
    try:
        os.lseek(fd, 0, os.SEEK_SET)
    except OSError:
        raise GuardError(
            ERROR_UNREADABLE,
            "artifact could not be positioned for reading",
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


# --------------------------------------------------------------------------
# Verification result
# --------------------------------------------------------------------------

class VerifiedArtifact:
    """An artifact that passed independent integrity verification.

    Immutable. Represents an ACCEPTED integrity result: the contract payload
    normalized cleanly, the path is contained in the authorized root, the
    file was a readable regular file, and its actual SHA-256 matched the
    caller's trusted expected digest.

    RESULT SEMANTICS (P0-050-R2):
      * This is an ORDINARY PROCESS-LOCAL RESULT, not a cryptographically
        authenticated attestation. It carries no signature, MAC, nonce or
        provenance; nothing in it proves that `verify_artifact` actually ran.
      * The constructor is public and is not sealed. A caller (or any code
        with access to this module) can construct a VerifiedArtifact directly,
        and a JSON record shaped like `to_dict()` can be produced outside the
        guard. Neither is proof that verification occurred.
      * Callers MUST NOT treat a manually constructed result, or an externally
        supplied "success" record, as evidence of verification. Only result
        objects returned by `verify_artifact`/`verify_payload_json` within
        the calling process carry the meaning of a completed verification;
        treat that object as a local capability, not a portable credential.
      * `to_dict()` is a serialization of metadata, not a verifiable token.
        Do not round-trip it through untrusted storage and trust it later.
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
        """Serialize the result metadata.

        This is plain metadata, NOT an authenticated attestation. A consumer
        must not treat a parsed copy of this mapping as proof that
        verification ran; only the live result object returned by
        `verify_artifact` within the process has that meaning.
        """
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
    #
    # CR-G02: the walk is anchored on a descriptor for the authorized root and
    # opens each component relative to the previous descriptor with O_NOFOLLOW,
    # so a directory replaced after the check cannot redirect the open. The
    # path is never re-resolved by name after the walk starts.
    # CR-G04: the platform capability check runs first and returns the open
    # flags it validated. The flags are built only after that check passes.
    dir_flags, file_flags = _require_supported_platform()
    root_real = _validate_root(artifact_root)
    relative_path = _normalize_artifact_path(artifact.resolved_path)

    # 4. Trusted expected digest (independent of the artifact metadata).
    expected = lookup_expected_digest(expected_digests, artifact.resolved_path)

    # 5. Actual digest through the contained descriptor.
    root_fd = _open_root_directory(root_real, dir_flags)
    try:
        artifact_fd = _open_artifact_fd(
            root_fd, relative_path, dir_flags, file_flags
        )
        try:
            actual = sha256_fd(artifact_fd)
        finally:
            os.close(artifact_fd)
    finally:
        os.close(root_fd)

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

def parse_expected_digest_json(text, field="expected"):
    """Parse the trusted expected-digest registry from JSON text.

    CR-G01: the registry is parsed through the ACCEPTED P0-052 strict JSON
    parser (`contract.parse_json`), not a second `json.loads` call. That gives
    the registry the same boundary guarantees as every other external input:

      * duplicate JSON object keys are rejected regardless of value equality
        (`contract_duplicate_key`), so a repeated registry key can never be
        silently overwritten;
      * nonstandard JSON constants (NaN, Infinity, -Infinity) are rejected
        (`contract_malformed`);
      * malformed JSON is rejected with a deterministic error.

    The parsed value is then validated as a digest mapping; a non-object
    registry (list, string, number, null) fails closed.
    """
    try:
        data = contract.parse_json(text)
    except contract.ContractError as exc:
        raise GuardError(exc.code, exc.message, field=exc.field)
    return validate_expected_digests(data)


def _load_expected_file(path):
    """Load the trusted expected-digest registry from a JSON file.

    The registry file is trusted input supplied by the caller (a separate
    file, not the artifact payload). Unknown top-level shapes fail closed.

    CR-G03: every external-input failure is converted to a deterministic
    GuardError at this boundary. That includes filesystem errors (missing
    path, permission denied, a directory, an encoding failure) and malformed
    Unicode in the registry itself (a UTF-8 decode error, a decode error on
    `surrogateescape` names, a `UnicodeError` raised while validating a key).
    No traceback escapes for external input; unrelated programming errors
    (TypeError, AttributeError, ...) are NOT caught.
    """
    try:
        with open(path, "r", encoding="utf-8") as handle:
            text = handle.read()
    except UnicodeDecodeError:
        raise GuardError(
            ERROR_MALFORMED_DIGEST,
            "trusted expected digest file is not valid UTF-8",
            field="expected",
        )
    except OSError:
        raise GuardError(
            ERROR_MISSING_DIGEST,
            "trusted expected digest file could not be read",
            field="expected",
        )
    except UnicodeError:
        raise GuardError(
            ERROR_MALFORMED_DIGEST,
            "trusted expected digest file could not be decoded",
            field="expected",
        )
    return parse_expected_digest_json(text, field="expected")


def _read_stdin_text():
    """Read the payload text from stdin as strict UTF-8.

    CR-G03: `sys.stdin.read()` uses the process locale encoding and raises an
    uncontrolled UnicodeDecodeError on invalid input bytes. The payload is a
    JSON document, which is UTF-8 by definition, so the bytes are decoded
    explicitly and a decode failure becomes a deterministic GuardError.
    """
    data = sys.stdin.buffer.read()
    try:
        return data.decode("utf-8")
    except UnicodeDecodeError:
        raise GuardError(
            contract.ERROR_MALFORMED,
            "payload is not valid UTF-8",
            field=None,
        )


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
                _read_stdin_text(), expected, args.root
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
# Filesystem containment (P0-050-R2, CR-G02)
#   * `artifact_root` must be an absolute path to an existing directory; it is
#     resolved once with realpath at the trust boundary.
#   * `resolved_path` must be relative (absolute paths are rejected), must not
#     contain a `..` segment, and must not contain empty segments.
#   * DESCRIPTOR-ANCHORED WALK: the root is opened as a directory descriptor
#     (O_DIRECTORY | O_NOFOLLOW). Each intermediate component is opened
#     relative to the previous descriptor with O_DIRECTORY | O_NOFOLLOW, and
#     the final component with O_RDONLY | O_NOFOLLOW | O_NONBLOCK. No path is
#     re-resolved by name after the walk starts, so an intermediate directory
#     replaced after a check cannot redirect the open.
#   * CONSERVATIVE SYMLINK POLICY: a symlink at ANY component of the path is
#     rejected as a symlink escape. O_NOFOLLOW refuses to follow it (Linux
#     reports ENOTDIR with O_DIRECTORY; ELOOP without it) and the guard
#     probes the rejected component with an lstat-equivalent call to report
#     the symlink deterministically. This includes a symlink that would
#     resolve inside the root. The policy is intentional and documented as
#     part of this remediation.
#   * PLATFORM: the walk requires O_DIRECTORY, O_NOFOLLOW and directory-
#     relative open (`os.open` with `dir_fd`). If the platform lacks any of
#     these, verification fails closed with `guard_unsupported_platform`; it
#     never falls back to a path-only containment check. (P0-050-R3,
#     CR-G04: the platform flags are built only after this capability check
#     passes and the module remains importable on a platform that lacks
#     O_DIRECTORY or O_NOFOLLOW; a missing primitive is never replaced by a
#     zero-valued flag.)
#   * The artifact must exist and be a regular file. Directories, FIFOs,
#     sockets and device nodes are rejected by the fstat check on the opened
#     descriptor.
#   * The digest is computed from the descriptor returned by the walk
#     (`sha256_fd`), not from a path opened a second time.
#   * LIMIT: this protects the verification walk. A caller that reopens the
#     path later (verification-to-consumption race, T7) is not protected.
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
#   guard_symlink_escape           a path component is a symlink (including
#                                  one that resolves inside the root)
#   guard_not_regular_file         directory/FIFO/socket/device or the root
#   guard_not_found                artifact does not exist
#   guard_unreadable               artifact exists but cannot be read
#   guard_missing_root             artifact root not supplied
#   guard_missing_path             resolved_path is null
#   guard_root_invalid             root is not an absolute existing directory
#   guard_unsupported_platform     platform lacks the required fs primitives
#   guard_invalid_path_encoding    path contains a lone surrogate
#   contract_*                     passed through from the P0-052 contract
#
# Trusted-registry parsing (P0-050-R2, CR-G01)
#   The expected-digest registry is parsed through the accepted P0-052 strict
#   JSON parser (`contract.parse_json`), not a second `json.loads` call. That
#   rejects duplicate registry keys regardless of value equality
#   (`contract_duplicate_key`), nonstandard JSON constants and malformed
#   JSON (`contract_malformed`). A non-object registry fails closed in
#   `validate_expected_digests`.
#
# Structured failure handling (P0-050-R2, CR-G03)
#   At the public boundary, malformed Unicode (a lone surrogate in a path or
#   registry key, an undecodable registry file or payload), filesystem
#   encoding failures and relevant I/O errors are converted to deterministic
#   GuardError values. No blanket except-clause is used: unrelated
#   programming errors are not suppressed.
#
# Unsupported-platform initialization (P0-050-R3, CR-G04)
#   The module does not evaluate O_DIRECTORY or O_NOFOLLOW at import time. It
#   stays importable on a platform that lacks either constant; importing it
#   raises no AttributeError. The open flags are built only after
#   `_require_supported_platform()` has confirmed the required primitives
#   (O_DIRECTORY, O_NOFOLLOW, directory-relative open, O_RDONLY) and returns
#   the validated (directory_flags, file_flags) pair. A missing primitive is
#   never replaced by a zero-valued flag and verification never continues
#   without O_DIRECTORY or O_NOFOLLOW: it fails closed with
#   `guard_unsupported_platform` before any open() call. Optional flags
#   (O_CLOEXEC, O_NONBLOCK) may be absent and default to 0.
#
# Result semantics (P0-050-R2)
#   A VerifiedArtifact is an ordinary process-local result, not a
#   cryptographically authenticated attestation. Its constructor is public and
#   its serialized form can be produced outside the guard. A caller must not
#   treat a manually constructed result or an externally supplied success
#   record as proof that verification ran.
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
#   * Verification-to-consumption race (T7): the guard hashes the file once
#     through a contained descriptor and returns a digest/metadata result. A
#     successful digest result is NOT a permanent guarantee about a path that
#     a consumer reopens later. If the caller consumes the path rather than
#     the verified bytes, an attacker able to replace the file in between is
#     not detected. A caller should consume the same descriptor or re-verify
#     immediately before use.
#   * No TOCTOU-free descriptor hand-off: the guard returns a digest/metadata
#     result, not an open file descriptor; the descriptor is closed before
#     the result is returned.
#   * The descriptor-anchored walk (CR-G02) protects the verification walk
#     itself. It is not a claim of complete TOCTOU protection.
#   * The conservative symlink policy rejects every symlink on the path,
#     including one that resolves inside the root.
#   * The authorized root itself is trusted; if the root is writable by an
#     attacker this guard does not prevent that.
#   * The expected-digest registry is trusted input; its own integrity is the
#     caller's responsibility.
#   * A VerifiedArtifact is a process-local result, not an authenticated
#     attestation; a manually constructed result or an externally supplied
#     success record is not proof that verification ran.
#   * No signature verification, transparency log, or network provenance is
#     performed. SHA-256 equality with a trusted digest is the only proof.
#   * No production integration, no mandatory enforcement, no CI wiring.

if __name__ == "__main__":
    sys.exit(main(sys.argv))
