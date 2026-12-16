#!/usr/bin/env python3
"""
release-artifact-contract.py — Release Artifact contract normalization.

P0-052-R1: a dedicated, self-contained Release Artifact contract module.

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

Usage (as a library):

    import importlib ...  # or load via the same pattern as the tests

    normalize_artifact({"classification": "verified", "resolved_path": "a/b"})

Usage (as a CLI):

    python3 scripts/release-artifact-contract.py normalize < input.json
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
ERROR_MISSING_FIELD = "contract_missing_field"

# The release artifact domain tag, carried nowhere in output, but documented
# so the contract is explicitly scoped to this domain and not to design-merge.
DOMAIN = "release-artifact"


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


# --------------------------------------------------------------------------
# Alias resolution
# --------------------------------------------------------------------------

def _resolve_pair(data, canonical_key, legacy_key, label):
    """Resolve a canonical/legacy field pair from the input mapping.

    Returns the chosen raw value (or a sentinel for "absent").

    Rules:
      * canonical only        -> canonical wins
      * legacy only           -> legacy value is mapped, once
      * both present and equal-> accepted (canonical value used)
      * both present, unequal -> rejected (contract_conflict)
      * neither present       -> rejected (contract_missing)
    """
    _ABSENT = object()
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
# Normalization
# --------------------------------------------------------------------------

def normalize(data):
    """Normalize a release artifact input mapping to the canonical shape.

    Accepts canonical-only input, legacy-only input, or an equivalent dual
    representation. Rejects conflicting values, missing required fields,
    malformed values and unsupported classification values.

    Returns a dict with the canonical fields.
    """
    data = _coerce_mapping(data)

    raw_classification = _resolve_pair(
        data, CANONICAL_CLASSIFICATION, LEGACY_KIND, "classification"
    )
    raw_resolved_path = _resolve_pair(
        data, CANONICAL_RESOLVED_PATH, LEGACY_RESOLVED, "resolved_path"
    )

    # classification must be a string in the enum.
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

    # resolved_path must be a string, or null when the classification allows it.
    if raw_resolved_path is None:
        if raw_classification not in NULLABLE_RESOLVED_PATH_CLASSIFICATIONS:
            raise ContractError(
                ERROR_INVALID_VALUE,
                "resolved_path may be null only when classification is one of "
                "%s" % (", ".join(NULLABLE_RESOLVED_PATH_CLASSIFICATIONS)),
                field=CANONICAL_RESOLVED_PATH,
            )
    elif not _is_string(raw_resolved_path):
        raise ContractError(
            ERROR_MALFORMED,
            "resolved_path must be a string or null",
            field=CANONICAL_RESOLVED_PATH,
        )

    return {
        CANONICAL_CLASSIFICATION: raw_classification,
        CANONICAL_RESOLVED_PATH: raw_resolved_path,
    }


def normalize_strict(data):
    """Like normalize() but also rejects unknown/extra fields.

    Used where the boundary will not tolerate unmodeled keys. The base
    normalize() intentionally ignores unrelated keys so callers can pass a
    larger record.
    """
    data = _coerce_mapping(data)
    allowed = {
        CANONICAL_CLASSIFICATION,
        CANONICAL_RESOLVED_PATH,
        LEGACY_KIND,
        LEGACY_RESOLVED,
    }
    extra = [k for k in data.keys() if k not in allowed]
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

def serialize_canonical(normalized):
    """Serialize to the canonical output shape (canonical fields only)."""
    return {
        CANONICAL_CLASSIFICATION: normalized[CANONICAL_CLASSIFICATION],
        CANONICAL_RESOLVED_PATH: normalized[CANONICAL_RESOLVED_PATH],
    }


def serialize_compatible(normalized):
    """Serialize preserving legacy output compatibility.

    Emits the canonical fields AND the legacy aliases with identical values,
    as an explicit, tested transitional output. Only used during the migration
    window while legacy consumers exist.
    """
    return {
        CANONICAL_CLASSIFICATION: normalized[CANONICAL_CLASSIFICATION],
        CANONICAL_RESOLVED_PATH: normalized[CANONICAL_RESOLVED_PATH],
        LEGACY_KIND: normalized[CANONICAL_CLASSIFICATION],
        LEGACY_RESOLVED: normalized[CANONICAL_RESOLVED_PATH],
    }


# --------------------------------------------------------------------------
# CLI
# --------------------------------------------------------------------------

def _read_stdin():
    try:
        return json.load(sys.stdin)
    except Exception:
        raise ContractError(ERROR_MALFORMED, "input is not valid JSON", field=None)


def _emit(obj):
    sys.stdout.write(json.dumps(obj, sort_keys=True))
    sys.stdout.write("\n")


def main(argv):
    if len(argv) >= 2 and argv[1] in ("-h", "--help"):
        sys.stdout.write(__doc__)
        return 0
    if len(argv) < 2 or argv[1] != "normalize":
        sys.stderr.write("usage: release-artifact-contract.py normalize\n")
        return 2
    try:
        data = _read_stdin()
        _emit(serialize_canonical(normalize(data)))
        return 0
    except ContractError as exc:
        _emit(exc.to_dict())
        return 1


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
#     contract_invalid_value   unsupported classification or bad nullability
#     contract_malformed       not a mapping / wrong type / bad JSON
#     contract_missing_field   (reserved) canonical field missing
#
# Serialization
#   * canonical:  {"classification": ..., "resolved_path": ...}
#   * compatible: canonical + {"kind": ..., "resolved": ...} (migration window)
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
