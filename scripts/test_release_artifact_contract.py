#!/usr/bin/env python3
"""Tests for scripts/release-artifact-contract.py (P0-052-R2).

Run with:

    python3 scripts/test_release_artifact_contract.py

Deterministic, non-Docker, synthetic fixtures only. No external release
assets are downloaded.

Covers the Release Artifact contract: canonical-only input, legacy-only input,
equivalent dual representation, conflicting classification aliases, conflicting
path aliases, missing required fields, malformed input types, unsupported
classification values, nullability invariants, canonical serialization,
legacy-compatible serialization, error determinism, duplicate-key rejection
(CR-001), path value validation (CR-002), serializer boundary validation
(CR-003), strict CLI boundary semantics (CR-004), version identification and
compatibility policy (CR-005), and the guarantee that the design-merge
classification is unchanged (it lives in logos_branches.clj and is not touched
by this module).
"""

import importlib.machinery
import importlib.util
import json
import pathlib
import subprocess
import sys
import unittest

sys.dont_write_bytecode = True

SCRIPT_PATH = pathlib.Path(__file__).resolve().parent / "release-artifact-contract.py"


def load_contract():
    """Load scripts/release-artifact-contract.py without running its CLI."""
    loader = importlib.machinery.SourceFileLoader(
        "release_artifact_contract_helper", str(SCRIPT_PATH)
    )
    spec = importlib.util.spec_from_loader(
        "release_artifact_contract_helper", loader
    )
    module = importlib.util.module_from_spec(spec)
    loader.exec_module(module)
    return module


rac = load_contract()


def run_cli(stdin_text, *args):
    """Run the script CLI, return (exit_code, parsed_json_output)."""
    proc = subprocess.run(
        ["python3", str(SCRIPT_PATH), *args],
        input=stdin_text,
        capture_output=True,
        text=True,
    )
    out = proc.stdout.strip()
    return proc.returncode, (json.loads(out) if out else None)


class CanonicalInputTests(unittest.TestCase):
    def test_canonical_only_normalizes(self):
        result = rac.normalize(
            {"classification": "verified", "resolved_path": "dist/app.wasm"}
        )
        self.assertEqual(result.classification, "verified")
        self.assertEqual(result.resolved_path, "dist/app.wasm")

    def test_canonical_only_each_enum_value(self):
        for value in ("verified", "tampered"):
            result = rac.normalize(
                {"classification": value, "resolved_path": "x"}
            )
            self.assertEqual(result.classification, value)


class LegacyInputTests(unittest.TestCase):
    def test_legacy_only_normalizes(self):
        result = rac.normalize({"kind": "verified", "resolved": "dist/app.wasm"})
        self.assertEqual(result.classification, "verified")
        self.assertEqual(result.resolved_path, "dist/app.wasm")

    def test_legacy_only_nullable(self):
        result = rac.normalize({"kind": "missing", "resolved": None})
        self.assertEqual(result.classification, "missing")
        self.assertIsNone(result.resolved_path)


class DualEquivalentTests(unittest.TestCase):
    def test_equivalent_dual_representation_accepted(self):
        result = rac.normalize(
            {
                "classification": "verified",
                "resolved_path": "dist/app.wasm",
                "kind": "verified",
                "resolved": "dist/app.wasm",
            }
        )
        self.assertEqual(result.classification, "verified")
        self.assertEqual(result.resolved_path, "dist/app.wasm")


class ConflictTests(unittest.TestCase):
    def test_conflicting_classification_aliases_rejected(self):
        with self.assertRaises(rac.ContractError) as ctx:
            rac.normalize(
                {"classification": "verified", "kind": "tampered",
                 "resolved_path": "a"}
            )
        self.assertEqual(ctx.exception.code, rac.ERROR_CONFLICT)

    def test_conflicting_path_aliases_rejected(self):
        with self.assertRaises(rac.ContractError) as ctx:
            rac.normalize(
                {"classification": "verified", "resolved_path": "a",
                 "resolved": "b", "kind": "verified"}
            )
        self.assertEqual(ctx.exception.code, rac.ERROR_CONFLICT)

    def test_conflict_error_payload_deterministic(self):
        with self.assertRaises(rac.ContractError) as ctx:
            rac.normalize(
                {"classification": "verified", "kind": "tampered",
                 "resolved_path": "a"}
            )
        self.assertEqual(
            ctx.exception.to_dict(),
            {
                "error": {
                    "code": rac.ERROR_CONFLICT,
                    "message": "conflicting canonical 'classification' and "
                    "legacy 'kind' values",
                    "field": "classification",
                }
            },
        )


class MissingFieldTests(unittest.TestCase):
    def test_missing_classification_pair_rejected(self):
        with self.assertRaises(rac.ContractError) as ctx:
            rac.normalize({"resolved_path": "a"})
        self.assertEqual(ctx.exception.code, rac.ERROR_MISSING)

    def test_missing_resolved_path_pair_rejected(self):
        with self.assertRaises(rac.ContractError) as ctx:
            rac.normalize({"classification": "verified"})
        self.assertEqual(ctx.exception.code, rac.ERROR_MISSING)

    def test_empty_object_rejected(self):
        with self.assertRaises(rac.ContractError) as ctx:
            rac.normalize({})
        self.assertEqual(ctx.exception.code, rac.ERROR_MISSING)


class MalformedInputTests(unittest.TestCase):
    def test_non_mapping_rejected(self):
        with self.assertRaises(rac.ContractError) as ctx:
            rac.normalize(["not", "a", "mapping"])
        self.assertEqual(ctx.exception.code, rac.ERROR_MALFORMED)

    def test_classification_wrong_type_rejected(self):
        with self.assertRaises(rac.ContractError) as ctx:
            rac.normalize({"classification": 123, "resolved_path": "a"})
        self.assertEqual(ctx.exception.code, rac.ERROR_MALFORMED)

    def test_resolved_path_wrong_type_rejected(self):
        with self.assertRaises(rac.ContractError) as ctx:
            rac.normalize({"classification": "verified", "resolved_path": 7})
        self.assertEqual(ctx.exception.code, rac.ERROR_MALFORMED)


class UnsupportedClassificationTests(unittest.TestCase):
    def test_unsupported_value_rejected(self):
        with self.assertRaises(rac.ContractError) as ctx:
            rac.normalize({"classification": "bogus", "resolved_path": "a"})
        self.assertEqual(ctx.exception.code, rac.ERROR_INVALID_VALUE)

    def test_unsupported_legacy_value_rejected(self):
        with self.assertRaises(rac.ContractError) as ctx:
            rac.normalize({"kind": "bogus", "resolved": "a"})
        self.assertEqual(ctx.exception.code, rac.ERROR_INVALID_VALUE)


class NullabilityInvariantTests(unittest.TestCase):
    def test_verified_cannot_be_null(self):
        with self.assertRaises(rac.ContractError) as ctx:
            rac.normalize({"classification": "verified", "resolved_path": None})
        self.assertEqual(ctx.exception.code, rac.ERROR_INVALID_VALUE)

    def test_tampered_cannot_be_null(self):
        with self.assertRaises(rac.ContractError) as ctx:
            rac.normalize({"classification": "tampered", "resolved_path": None})
        self.assertEqual(ctx.exception.code, rac.ERROR_INVALID_VALUE)

    def test_missing_may_be_null(self):
        result = rac.normalize(
            {"classification": "missing", "resolved_path": None}
        )
        self.assertIsNone(result.resolved_path)

    def test_unknown_may_be_null(self):
        result = rac.normalize(
            {"classification": "unknown", "resolved_path": None}
        )
        self.assertIsNone(result.resolved_path)


class PathValueValidationTests(unittest.TestCase):
    """CR-002: empty, whitespace-only, and NUL-containing paths are rejected
    identically for canonical and legacy representations."""

    def test_empty_canonical_path_rejected(self):
        with self.assertRaises(rac.ContractError) as ctx:
            rac.normalize({"classification": "verified", "resolved_path": ""})
        self.assertEqual(ctx.exception.code, rac.ERROR_INVALID_VALUE)

    def test_empty_legacy_path_rejected(self):
        with self.assertRaises(rac.ContractError) as ctx:
            rac.normalize({"kind": "verified", "resolved": ""})
        self.assertEqual(ctx.exception.code, rac.ERROR_INVALID_VALUE)

    def test_whitespace_only_path_rejected(self):
        for bad in ("   ", "\t", "\n", " \t\n "):
            with self.subTest(bad=bad):
                with self.assertRaises(rac.ContractError) as ctx:
                    rac.normalize(
                        {"classification": "verified", "resolved_path": bad}
                    )
                self.assertEqual(ctx.exception.code, rac.ERROR_INVALID_VALUE)

    def test_nul_character_path_rejected(self):
        with self.assertRaises(rac.ContractError) as ctx:
            rac.normalize(
                {"classification": "verified", "resolved_path": "a\x00b"}
            )
        self.assertEqual(ctx.exception.code, rac.ERROR_INVALID_VALUE)

    def test_legacy_path_gets_identical_validation(self):
        with self.assertRaises(rac.ContractError) as ctx:
            rac.normalize({"kind": "verified", "resolved": "a\x00b"})
        self.assertEqual(ctx.exception.code, rac.ERROR_INVALID_VALUE)

    def test_valid_path_is_not_trimmed(self):
        result = rac.normalize(
            {"classification": "verified", "resolved_path": "  dist/app.wasm  "}
        )
        self.assertEqual(result.resolved_path, "  dist/app.wasm  ")


class SerializationTests(unittest.TestCase):
    def test_canonical_serialization(self):
        normalized = rac.normalize(
            {"kind": "verified", "resolved": "dist/app.wasm"}
        )
        out = rac.serialize_canonical(normalized)
        self.assertEqual(
            out, {"classification": "verified", "resolved_path": "dist/app.wasm"}
        )

    def test_canonical_serialization_accepts_raw_mapping(self):
        out = rac.serialize_canonical(
            {"classification": "verified", "resolved_path": "dist/app.wasm"}
        )
        self.assertEqual(
            out, {"classification": "verified", "resolved_path": "dist/app.wasm"}
        )

    def test_legacy_compatible_serialization(self):
        normalized = rac.normalize(
            {"classification": "verified", "resolved_path": "dist/app.wasm"}
        )
        out = rac.serialize_compatible(normalized)
        self.assertEqual(
            out,
            {
                "classification": "verified",
                "resolved_path": "dist/app.wasm",
                "kind": "verified",
                "resolved": "dist/app.wasm",
            },
        )

    def test_compatible_alias_matches_canonical(self):
        normalized = rac.normalize(
            {"classification": "tampered", "resolved_path": "p"}
        )
        out = rac.serialize_compatible(normalized)
        self.assertEqual(out["kind"], out["classification"])
        self.assertEqual(out["resolved"], out["resolved_path"])


class SerializerBoundaryTests(unittest.TestCase):
    """CR-003: public serializers must not emit invalid or conflicting payloads
    when called directly with malformed or conflicting input."""

    def test_canonical_serializer_rejects_conflict(self):
        with self.assertRaises(rac.ContractError) as ctx:
            rac.serialize_canonical(
                {"classification": "verified", "kind": "tampered",
                 "resolved_path": "a"}
            )
        self.assertEqual(ctx.exception.code, rac.ERROR_CONFLICT)

    def test_compatible_serializer_rejects_conflict(self):
        with self.assertRaises(rac.ContractError) as ctx:
            rac.serialize_compatible(
                {"classification": "verified", "kind": "tampered",
                 "resolved_path": "a"}
            )
        self.assertEqual(ctx.exception.code, rac.ERROR_CONFLICT)

    def test_canonical_serializer_rejects_missing_field(self):
        with self.assertRaises(rac.ContractError) as ctx:
            rac.serialize_canonical({"classification": "verified"})
        self.assertEqual(ctx.exception.code, rac.ERROR_MISSING)

    def test_serializer_rejects_invalid_path(self):
        with self.assertRaises(rac.ContractError) as ctx:
            rac.serialize_canonical(
                {"classification": "verified", "resolved_path": ""}
            )
        self.assertEqual(ctx.exception.code, rac.ERROR_INVALID_VALUE)

    def test_serializer_rejects_unknown_field(self):
        with self.assertRaises(rac.ContractError) as ctx:
            rac.serialize_compatible(
                {"classification": "verified", "resolved_path": "a",
                 "bogus": 1}
            )
        self.assertEqual(ctx.exception.code, rac.ERROR_MALFORMED)


class ErrorDeterminismTests(unittest.TestCase):
    def test_same_bad_input_same_error_twice(self):
        bad = {"classification": "verified", "kind": "tampered",
               "resolved_path": "a"}
        with self.assertRaises(rac.ContractError) as first:
            rac.normalize(bad)
        with self.assertRaises(rac.ContractError) as second:
            rac.normalize(bad)
        self.assertEqual(
            first.exception.to_dict(), second.exception.to_dict()
        )

    def test_error_payload_stable(self):
        payloads = []
        for _ in range(2):
            with self.assertRaises(rac.ContractError) as ctx:
                rac.normalize({"classification": "bogus", "resolved_path": "a"})
            payloads.append(ctx.exception.to_dict())
        self.assertEqual(payloads[0], payloads[1])
        self.assertEqual(
            payloads[0],
            {
                "error": {
                    "code": rac.ERROR_INVALID_VALUE,
                    "message": "unsupported classification value 'bogus'",
                    "field": "classification",
                }
            },
        )


class NormalizeStrictTests(unittest.TestCase):
    def test_extra_field_rejected(self):
        with self.assertRaises(rac.ContractError) as ctx:
            rac.normalize_strict(
                {"classification": "verified", "resolved_path": "a",
                 "surprise": 1}
            )
        self.assertEqual(ctx.exception.code, rac.ERROR_MALFORMED)

    def test_clean_input_accepted(self):
        result = rac.normalize_strict(
            {"classification": "verified", "resolved_path": "a"}
        )
        self.assertEqual(result.classification, "verified")


class DuplicateJsonKeyTests(unittest.TestCase):
    """CR-001: duplicate JSON object keys are rejected at the parse boundary,
    regardless of whether the values are equal."""

    def test_duplicate_canonical_field_rejected(self):
        text = '{"classification": "verified", "classification": "tampered", ' \
               '"resolved_path": "a"}'
        with self.assertRaises(rac.ContractError) as ctx:
            rac.parse_json(text)
        self.assertEqual(ctx.exception.code, rac.ERROR_DUPLICATE)

    def test_duplicate_legacy_field_rejected(self):
        text = '{"kind": "verified", "kind": "verified", ' \
               '"resolved": "a"}'
        with self.assertRaises(rac.ContractError) as ctx:
            rac.parse_json(text)
        self.assertEqual(ctx.exception.code, rac.ERROR_DUPLICATE)

    def test_equivalent_duplicate_values_rejected(self):
        text = '{"classification": "verified", "classification": "verified", ' \
               '"resolved_path": "a"}'
        with self.assertRaises(rac.ContractError) as ctx:
            rac.parse_json(text)
        self.assertEqual(ctx.exception.code, rac.ERROR_DUPLICATE)

    def test_duplicate_key_error_field_is_first_duplicate(self):
        text = '{"resolved_path": "a", "resolved_path": "b", ' \
               '"classification": "verified"}'
        with self.assertRaises(rac.ContractError) as ctx:
            rac.parse_json(text)
        self.assertEqual(ctx.exception.field, "resolved_path")

    def test_cli_rejects_duplicate_keys_with_nonzero_exit(self):
        code, out = run_cli(
            '{"classification": "verified", "classification": "verified", '
            '"resolved_path": "a"}',
            "normalize",
        )
        self.assertNotEqual(code, 0)
        self.assertEqual(out["error"]["code"], rac.ERROR_DUPLICATE)


class StrictCliBoundaryTests(unittest.TestCase):
    """CR-004: the CLI uses strict normalization and rejects unsupported
    arguments and nonstandard JSON constants."""

    def test_cli_rejects_unknown_field(self):
        code, out = run_cli(
            json.dumps({"classification": "verified", "resolved_path": "a",
                        "extra": 1}),
            "normalize",
        )
        self.assertNotEqual(code, 0)
        self.assertEqual(out["error"]["code"], rac.ERROR_MALFORMED)

    def test_cli_rejects_nan_constant(self):
        code, out = run_cli(
            '{"classification": "verified", "resolved_path": NaN}',
            "normalize",
        )
        self.assertNotEqual(code, 0)
        self.assertEqual(out["error"]["code"], rac.ERROR_MALFORMED)

    def test_cli_rejects_infinity_constant(self):
        code, out = run_cli(
            '{"classification": "verified", "resolved_path": Infinity}',
            "normalize",
        )
        self.assertNotEqual(code, 0)
        self.assertEqual(out["error"]["code"], rac.ERROR_MALFORMED)

    def test_cli_rejects_extra_argument(self):
        code, out = run_cli(
            json.dumps({"classification": "verified", "resolved_path": "a"}),
            "normalize",
            "surprise",
        )
        self.assertEqual(code, 2)

    def test_cli_rejects_unknown_subcommand(self):
        code, out = run_cli("", "bogus")
        self.assertEqual(code, 2)


class CliTests(unittest.TestCase):
    def test_cli_canonical(self):
        code, out = run_cli(
            json.dumps({"kind": "verified", "resolved": "dist/app.wasm"}),
            "normalize",
        )
        self.assertEqual(code, 0)
        self.assertEqual(out["classification"], "verified")
        self.assertEqual(out["resolved_path"], "dist/app.wasm")

    def test_cli_error_exit_nonzero(self):
        code, out = run_cli(
            json.dumps({"classification": "bogus", "resolved_path": "a"}),
            "normalize",
        )
        self.assertNotEqual(code, 0)
        self.assertEqual(out["error"]["code"], rac.ERROR_INVALID_VALUE)

    def test_cli_invalid_json(self):
        code, out = run_cli("{not json", "normalize")
        self.assertNotEqual(code, 0)
        self.assertEqual(out["error"]["code"], rac.ERROR_MALFORMED)

    def test_cli_version_subcommand(self):
        code, out = run_cli("", "version")
        self.assertEqual(code, 0)
        self.assertEqual(out, {"contract_version": 1})


class VersionIdentificationTests(unittest.TestCase):
    """CR-005: contract version 1 is identified out-of-band."""

    def test_schema_version_constant(self):
        self.assertEqual(rac.SCHEMA_VERSION, 1)

    def test_contract_version_helper(self):
        self.assertEqual(rac.contract_version(), 1)


class DesignMergeUntouchedTests(unittest.TestCase):
    """The design-merge classification in logos_branches.clj is a different
    domain. This module must not import or reuse its fields."""

    def test_module_does_not_import_design_merge_namespace(self):
        text = SCRIPT_PATH.read_text()
        for forbidden in ("import logos_branches", "from logos_branches",
                          "logos_branches.clj:"):
            self.assertNotIn(forbidden, text)

    def test_contract_domain_is_separate(self):
        self.assertEqual(rac.DOMAIN, "release-artifact")
        self.assertNotIn("source-only", rac.CLASSIFICATION_ENUM)
        self.assertNotIn("target-only", rac.CLASSIFICATION_ENUM)
        self.assertNotIn("identical", rac.CLASSIFICATION_ENUM)
        self.assertNotIn("conflict", rac.CLASSIFICATION_ENUM)


if __name__ == "__main__":
    unittest.main()
