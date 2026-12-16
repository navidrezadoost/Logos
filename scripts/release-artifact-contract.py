#!/usr/bin/env python3
"""
release-artifact-contract.py — Release Artifact contract normalization.

P0-052: a dedicated, self-contained Release Artifact contract module.

The canonical field pair is `classification` + `resolved_path`. The legacy
aliases `kind` + `resolved` are accepted **on input only** through an explicit
compatibility adapter and are normalized to the canonical pair. The aliases
apply exclusively to the Release Artifact domain; they are NOT aliases for the
design-branch merge classification fields in `logos_branches.clj` (that
`:kind` belongs to a different domain and is untouched here).

This module performs classification *normalization* only. Classification
metadata is untrusted input: normalization never constitutes artifact
verification. Actual artifact verification and enforcement are out of scope
(P0-050).

Contract summary (see the specification comment block at the end of this
module for the full written policy):

  * canonical fields: classification, resolved_path
  * legacy input aliases: kind, resolved
  * classification enum: verified | missing | tampered | unknown
  * resolved_path: string path, or null only when classification is
    `missing` or `unknown`
  * schema version: 1
  * deterministic error structure: {"error": {"code": ..., "message": ...,
    "field": ...}}

Identity of contract version 1 is out-of-band (see the "Contract versioning"
section of the specification): `SCHEMA_VERSION`, the `contract_version()`
helper and the CLI `version` subcommand report `1`. No payload field is
required to carry the version.

Usage (as a library):

    contract = load_module("/path/to/release-artifact-contract.py")
    normalized = contract.normalize(
        {"classification": "verified", "resolved_path": "a/b"}
    )

Usage (as a CLI):

    python3 scripts/release-artifact-contract.py normalize < input.json
    python3 scripts/release-artifact-contract.py version
    python3 scripts/release-artifact-contract.py --help

The module does not download anything and does not touch the network.
"""

import json
import sys


# --------------------------------------------------------------------------
# Contract constants
# --------------------------------------------------------------------------

SCHEMA_VERSION = 1

# Canonical field names.
CANONICAL_CLASSIFICATION = "classification"
CANONICAL_RESOLVED_PATH = "resolved_path"

# Legacy compatibility input aliases (input only).
LEGACY_KIND = "kind"
LEGACY_RESOLVED = "resolved"

CLASSIFICATION_ENUM = ("verified", "missing", "tampered", "unknown")

# The ONLY classifications that permit a null resolved_path.
NULLABLE_RESOLVED_PATH_CLASSIFICATIONS = ("missing", "unknown")

# Deterministic error codes.
ERROR_CONFLICT = "contract_conflict"
ERROR_MISSING = "contract_missing"
ERROR_INVALID_VALUE = "contract_invalid_value"
ERROR_MALFORMED = "contract_malformed"
ERROR_DUPLICATE = "contract_duplicate_key"

# The release artifact domain tag, carried nowhere in output, but documented
# so the contract is explicitly scoped to this domain and not to design-merge.
DOMAIN = "release-artifact"

# Allowed keys at the strict external boundary.
ALLOWED_KEYS = frozenset(
    {
        CANONICAL_CLASSIFICATION,
        CANONICAL_RESOLVED_PATH,
        LEGACY_KIND,
        LEGACY_RESOLVED,
    }
)


# --------------------------------------------------------------------------
# Errors
# --------------------------------------------------------------------------

class ContractError(Exception):
    """A deterministic release-artifact contract error.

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
# Input validation helpers
# --------------------------------------------------------------------------

def _is_string(value):
    return isinstance(value, str)


def _coerce_mapping(data):
    if not isinstance(data, dict):
        raise ContractError(
            ERROR_MALFORMED,
            "artifact input must be a mapping object",
            field=None,
        )
    return data


def _validate_path_value(value, field):
    """Validate a resolved_path (or legacy resolved) value.

    Returns the value unchanged (never trims or rewrites a valid path).

    Rules:
      * must be a string (null is handled by the nullability rule before
        this helper is called);
      * must be non-empty;
      * must not be whitespace-only;
      * must not contain a NUL character ("\\x00").
    """
    if not _is_string(value):
        raise ContractError(
            ERROR_MALFORMED,
            "resolved_path must be a string or null",
            field=field,
        )
    if value == "" or value.strip() == "":
        raise ContractError(
            ERROR_INVALID_VALUE,
            "resolved_path must not be empty or whitespace-only",
            field=field,
        )
    if "\x00" in value:
        raise ContractError(
            ERROR_INVALID_VALUE,
            "resolved_path must not contain a NUL character",
            field=field,
        )
    return value


# --------------------------------------------------------------------------
# Alias resolution
# --------------------------------------------------------------------------

def _resolve_pair(data, canonical_key, legacy_key):
    """Resolve a canonical/legacy field pair from the input mapping.

    Rules:
      * canonical only         -> canonical wins
      * legacy only            -> legacy value is mapped, once
      * both present and equal -> accepted (canonical value used)
      * both present, unequal  -> rejected (contract_conflict)
      * neither present        -> rejected (contract_missing)
    """
    has_canonical = canonical_key in data
    has_legacy = legacy_key in data

    if not has_canonical and not has_legacy:
        raise ContractError(
            ERROR_MISSING,
            "required field '%s' (or legacy alias '%s') is missing"
            % (canonical_key, legacy_key),
            field=canonical_key,
        )

    if has_canonical and has_legacy:
        canonical_value = data[canonical_key]
        legacy_value = data[legacy_key]
        if canonical_value != legacy_value:
            raise ContractError(
                ERROR_CONFLICT,
                "conflicting canonical '%s' and legacy '%s' values"
                % (canonical_key, legacy_key),
                field=canonical_key,
            )
        return canonical_value

    if has_canonical:
        return data[canonical_key]
    return data[legacy_key]


# --------------------------------------------------------------------------
# Validated representation
# --------------------------------------------------------------------------

class ValidatedArtifact:
    """A Release Artifact payload that has already passed validation.

    The only public way to build one is `normalize()` (or `normalize_strict()`).
    Serialization accepts either a `ValidatedArtifact` or a raw mapping, which
    it re-validates before emitting. This keeps the construction boundary
    enforceable: a caller cannot serialize malformed or conflicting data.
    """

    __slots__ = ("_classification", "_resolved_path")

    def __init__(self, classification, resolved_path):
        # Private-ish constructor; created by normalize() only. We still guard
        # against direct construction with bad types so the invariant holds
        # even if called directly.
        if classification not in CLASSIFICATION_ENUM:
            raise ContractError(
                ERROR_INVALID_VALUE,
                "unsupported classification value %r" % (classification,),
                field=CANONICAL_CLASSIFICATION,
            )
        if resolved_path is None:
            if classification not in NULLABLE_RESOLVED_PATH_CLASSIFICATIONS:
                raise ContractError(
                    ERROR_INVALID_VALUE,
                    "resolved_path may be null only when classification is one of "
                    "%s" % (", ".join(NULLABLE_RESOLVED_PATH_CLASSIFICATIONS)),
                    field=CANONICAL_RESOLVED_PATH,
                )
        else:
            _validate_path_value(resolved_path, CANONICAL_RESOLVED_PATH)
        object.__setattr__(self, "_classification", classification)
        object.__setattr__(self, "_resolved_path", resolved_path)

    def __setattr__(self, name, value):
        raise AttributeError("ValidatedArtifact is immutable")

    @property
    def classification(self):
        return self._classification

    @property
    def resolved_path(self):
        return self._resolved_path

    def to_canonical(self):
        return {
            CANONICAL_CLASSIFICATION: self._classification,
            CANONICAL_RESOLVED_PATH: self._resolved_path,
        }

    def __eq__(self, other):
        if isinstance(other, ValidatedArtifact):
            return (
                self._classification == other._classification
                and self._resolved_path == other._resolved_path
            )
        return NotImplemented

    def __repr__(self):
        return "ValidatedArtifact(classification=%r, resolved_path=%r)" % (
            self._classification,
            self._resolved_path,
        )


# --------------------------------------------------------------------------
# Normalization
# --------------------------------------------------------------------------

def normalize(data):
    """Normalize a release artifact input mapping to the canonical shape.

    Accepts canonical-only input, legacy-only input, or an equivalent dual
    representation. Rejects conflicting values, missing required fields,
    malformed values and unsupported classification values.

    This permissive form ignores unrelated keys: it is intended for TRUSTED
    INTERNAL composition (a larger record that already carries the contract
    fields). It is NOT the external input boundary; use `normalize_strict()`
    for untrusted external input (and the CLI does so).

    Returns a `ValidatedArtifact` holding the canonical fields.
    """
    data = _coerce_mapping(data)

    raw_classification = _resolve_pair(
        data, CANONICAL_CLASSIFICATION, LEGACY_KIND
    )
    raw_resolved_path = _resolve_pair(
        data, CANONICAL_RESOLVED_PATH, LEGACY_RESOLVED
    )

    if not _is_string(raw_classification):
        raise ContractError(
            ERROR_MALFORMED,
            "classification must be a string",
            field=CANONICAL_CLASSIFICATION,
        )
    if raw_classification not in CLASSIFICATION_ENUM:
        raise ContractError(
            ERROR_INVALID_VALUE,
            "unsupported classification value %r" % (raw_classification,),
            field=CANONICAL_CLASSIFICATION,
        )

    if raw_resolved_path is not None:
        _validate_path_value(raw_resolved_path, CANONICAL_RESOLVED_PATH)

    return ValidatedArtifact(raw_classification, raw_resolved_path)


def normalize_strict(data):
    """Strict external-input normalization.

    Rejects unknown/extra fields in addition to everything normalize() checks.
    This is the default external boundary (and what the CLI uses).
    """
    data = _coerce_mapping(data)
    extra = [k for k in data.keys() if k not in ALLOWED_KEYS]
    if extra:
        raise ContractError(
            ERROR_MALFORMED,
            "unknown field(s): %s" % (", ".join(sorted(str(k) for k in extra)),),
            field=None,
        )
    return normalize(data)


# --------------------------------------------------------------------------
# Serialization
# --------------------------------------------------------------------------

def _ensure_valid(normalized):
    """Return a ValidatedArtifact, re-validating a raw mapping if needed."""
    if isinstance(normalized, ValidatedArtifact):
        return normalized
    # Re-validate any raw mapping supplied directly so serialization can never
    # emit an invalid or conflicting payload.
    return normalize_strict(normalized)


def serialize_canonical(normalized):
    """Serialize to the canonical output shape (canonical fields only).

    Accepts a ValidatedArtifact, or a raw mapping which is re-validated first.
    """
    return _ensure_valid(normalized).to_canonical()


def serialize_compatible(normalized):
    """Serialize preserving legacy output compatibility.

    Emits the canonical fields AND the legacy aliases with identical values,
    as an explicit, tested transitional output. Only used during the migration
    window while legacy consumers exist.

    Accepts a ValidatedArtifact, or a raw mapping which is re-validated first.
    """
    artifact = _ensure_valid(normalized)
    return {
        CANONICAL_CLASSIFICATION: artifact.classification,
        CANONICAL_RESOLVED_PATH: artifact.resolved_path,
        LEGACY_KIND: artifact.classification,
        LEGACY_RESOLVED: artifact.resolved_path,
    }


def contract_version():
    """Report the contract schema version (out-of-band, no payload field)."""
    return SCHEMA_VERSION


# --------------------------------------------------------------------------
# JSON parsing boundary (CR-001)
# --------------------------------------------------------------------------

def _reject_duplicate_pairs(pairs):
    """object_pairs_hook that rejects duplicate JSON object keys.

    Python's default json decoder keeps the last value for a duplicate key,
    which would silently overwrite conflicting metadata. We keep the first
    occurrence's value but remember that the key appeared twice, then raise.
    Duplicate keys are rejected REGARDLESS of value equality.
    """
    seen = {}
    duplicates = []
    for key, value in pairs:
        if key in seen:
            duplicates.append(key)
        else:
            seen[key] = value
    if duplicates:
        # Deterministic: report the first duplicate key in first-seen order.
        raise ContractError(
            ERROR_DUPLICATE,
            "duplicate JSON object key(s): %s"
            % (", ".join(sorted(set(duplicates))),),
            field=duplicates[0],
        )
    return seen


def _reject_nonstandard_constant(value):
    """parse_constant hook: reject NaN / Infinity / -Infinity."""
    raise ContractError(
        ERROR_MALFORMED,
        "nonstandard JSON constant %r is not allowed" % (value,),
        field=None,
    )


def parse_json(text):
    """Parse JSON at the external boundary with duplicate-key rejection."""
    try:
        return json.loads(
            text,
            object_pairs_hook=_reject_duplicate_pairs,
            parse_constant=_reject_nonstandard_constant,
        )
    except ContractError:
        raise
    except Exception:
        raise ContractError(ERROR_MALFORMED, "input is not valid JSON", field=None)


# --------------------------------------------------------------------------
# CLI
# --------------------------------------------------------------------------

def _read_stdin():
    return parse_json(sys.stdin.read())


def _emit(obj):
    sys.stdout.write(json.dumps(obj, sort_keys=True, allow_nan=False))
    sys.stdout.write("\n")


def main(argv):
    if len(argv) >= 2 and argv[1] in ("-h", "--help"):
        sys.stdout.write(__doc__)
        return 0
    if len(argv) == 2 and argv[1] == "version":
        _emit({"contract_version": contract_version()})
        return 0
    if len(argv) == 2 and argv[1] == "normalize":
        try:
            data = _read_stdin()
            artifact = normalize_strict(data)
            _emit(serialize_canonical(artifact))
            return 0
        except ContractError as exc:
            _emit(exc.to_dict())
            return 1
    sys.stderr.write(
        "usage: release-artifact-contract.py <normalize|version>\n"
    )
    return 2


# --------------------------------------------------------------------------
# Contract specification
# --------------------------------------------------------------------------
#
# Release Artifact Contract — v1 specification
#
# Domain: release-artifact. This contract is separate from the design-branch
# merge classification (:kind in logos_branches.clj). Do not reuse or alias
# those design-merge fields.
#
# Canonical fields
#   classification  : required. One of:
#                       verified | missing | tampered | unknown
#   resolved_path   : required (key must be present). A string path, or null.
#
# Legacy input aliases (input ONLY, normalized to canonical)
#   kind            -> classification
#   resolved        -> resolved_path
#
# Field resolution rules
#   * canonical only         -> accepted
#   * legacy only            -> accepted, mapped to canonical
#   * both, equal values     -> accepted
#   * both, unequal values   -> rejected (contract_conflict)
#   * neither                -> rejected (contract_missing)
#   * duplicate JSON keys    -> rejected (contract_duplicate_key), regardless
#                               of whether the values are equal
#
# Path validation
#   resolved_path (canonical) and resolved (legacy) get identical validation:
#   it must be a string, non-empty, not whitespace-only, and must not contain
#   a NUL character. Valid paths are never trimmed or rewritten.
#   Filesystem containment, symlink resolution, digest verification and
#   path-traversal enforcement are P0-050 responsibilities, not this contract.
#
# Nullability
#   resolved_path may be null ONLY when classification is `missing` or
#   `unknown`. For `verified` and `tampered`, resolved_path must be a string.
#
# Deterministic error structure
#   {"error": {"code": <str>, "message": <str>, "field": <str|null>}}
#   Codes:
#     contract_conflict        conflicting canonical and legacy values
#     contract_missing         required field/alias pair absent
#     contract_invalid_value   unsupported classification, bad nullability,
#                              or invalid path value (empty/whitespace/NUL)
#     contract_malformed       not a mapping / wrong type / bad JSON /
#                              unknown field / nonstandard JSON constant
#     contract_duplicate_key   duplicate JSON object key at parse boundary
#
# Serialization
#   * canonical:  {"classification": ..., "resolved_path": ...}
#   * compatible: canonical + {"kind": ..., "resolved": ...} (migration window)
#   Public serializers accept a ValidatedArtifact or a raw mapping; a raw
#   mapping is re-validated through normalize_strict() first, so a serializer
#   can never emit an invalid or conflicting payload.
#
# Contract versioning (v1)
#   Contract version 1 is identified out-of-band, not by a payload field:
#     * module constant SCHEMA_VERSION == 1
#     * contract_version() returns 1
#     * CLI `version` subcommand prints {"contract_version": 1}
#   Callers that need the version use one of these. No version field is
#   required in the artifact payload.
#
# Compatibility policy
#   * Compatibility output (serialize_compatible) is opt-in per caller; it is
#     NOT the default output (serialize_canonical is).
#   * The migration window is owned by the Product Owner/CTO; it ends when
#     the PO decides no legacy caller remains.
#   * Alias removal criteria: aliases (kind/resolved input and the compatible
#     output form) are removed in a later major version once every known
#     caller consumes canonical fields. Removal requires separate approval.
#   * Both canonical and compatibility representations are deterministic
#     (sorted keys, no NaN/Infinity on emit).
#
# Classification metadata is UNTRUSTED input. normalize() does not verify any
# artifact; it only validates and normalizes the classification payload.
#
# Interface provenance: no pre-existing Release Artifact producer or consumer
# was found in the synchronized source. This interface is newly introduced;
# no backward-compatibility with deployed consumers is claimed.
#
# Migration / rollback
#   * canonical is the target shape.
#   * compatible serialization exists for the migration window only; it is
#     removed in a later major version under separate approval.
#   * rollback: revert this module and any caller to the prior state; there is
#     no persisted data to migrate.

if __name__ == "__main__":
    sys.exit(main(sys.argv))
