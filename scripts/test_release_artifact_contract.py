#!/usr/bin/env python3
"""Tests for scripts/release-artifact-contract.py (P0-052-R1).

Run with:

    python3 scripts/test_release_artifact_contract.py

Deterministic, non-Docker, synthetic fixtures only. No external release
assets are downloaded.

Covers the Release Artifact contract: canonical-only input, legacy-only input,
equivalent dual representation, conflicting classification aliases, conflicting
path aliases, missing required fields, malformed input types, unsupported
classification values, nullability invariants, canonical serialization,
legacy-compatible serialization, error determinism, and the guarantee that the
design-merge classification is unchanged (it lives in logos_branches.clj and is
not touched by this module).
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


def err_code(fn):
    """Return the deterministic error code raised by fn()."""
    try:
        fn()
    except rac.ContractError as exc:
        return exc.code
    return None


def run_cli(stdin_text):
    """Run the script CLI, return (exit_code, parsed_json_output)."""
    proc = subprocess.run(
        ["python3", str(SCRIPT_PATH), "normalize"],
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
        self.assertEqual(result["classification"], "verified")
        self.assertEqual(result["resolved_path"], "dist/app.wasm")

    def test_canonical_only_each_enum_value(self):
        for value in ("verified", "tampered"):
            result = rac.normalize(
                {"classification": value, "resolved_path": "x"}
            )
            self.assertEqual(result["classification"], value)


class LegacyInputTests(unittest.TestCase):
    def test_legacy_only_normalizes(self):
        result = rac.normalize({"kind": "verified", "resolved": "dist/app.wasm"})
        self.assertEqual(result["classification"], "verified")
        self.assertEqual(result["resolved_path"], "dist/app.wasm")

    def test_legacy_only_nullable(self):
        result = rac.normalize({"kind": "missing", "resolved": None})
        self.assertEqual(result["classification"], "missing")
        self.assertIsNone(result["resolved_path"])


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
        self.assertEqual(result["classification"], "verified")
        self.assertEqual(result["resolved_path"], "dist/app.wasm")


class ConflictTests(unittest.TestCase):
    def test_conflicting_classification_aliases_rejected(self):
        self.assertEqual(
            err_code(
                lambda: rac.normalize(
                    {"classification": "verified", "kind": "tampered",
                     "resolved_path": "a"}
                )
            ),
            rac.ERROR_CONFLICT,
        )

    def test_conflicting_path_aliases_rejected(self):
        self.assertEqual(
            err_code(
                lambda: rac.normalize(
                    {"classification": "verified", "resolved_path": "a",
                     "resolved": "b", "kind": "verified"}
                )
            ),
            rac.ERROR_CONFLICT,
        )

    def test_conflict_error_structure_deterministic(self):
        try:
            rac.normalize({"classification": "verified", "kind": "tampered",
                           "resolved_path": "a"})
        except rac.ContractError as exc:
            payload = exc.to_dict()
        self.assertEqual(set(payload.keys()), {"error"})
        self.assertEqual(set(payload["error"].keys()),
                         {"code", "message", "field"})
        self.assertEqual(payload["error"]["code"], rac.ERROR_CONFLICT)


class MissingFieldTests(unittest.TestCase):
    def test_missing_classification_pair_rejected(self):
        self.assertEqual(
            err_code(lambda: rac.normalize({"resolved_path": "a"})),
            rac.ERROR_MISSING,
        )

    def test_missing_resolved_path_pair_rejected(self):
        self.assertEqual(
            err_code(lambda: rac.normalize({"classification": "verified"})),
            rac.ERROR_MISSING,
        )

    def test_empty_object_rejected(self):
        self.assertEqual(err_code(lambda: rac.normalize({})), rac.ERROR_MISSING)


class MalformedInputTests(unittest.TestCase):
    def test_non_mapping_rejected(self):
        self.assertEqual(
            err_code(lambda: rac.normalize(["not", "a", "mapping"])),
            rac.ERROR_MALFORMED,
        )

    def test_classification_wrong_type_rejected(self):
        self.assertEqual(
            err_code(
                lambda: rac.normalize(
                    {"classification": 123, "resolved_path": "a"}
                )
            ),
            rac.ERROR_MALFORMED,
        )

    def test_resolved_path_wrong_type_rejected(self):
        self.assertEqual(
            err_code(
                lambda: rac.normalize(
                    {"classification": "verified", "resolved_path": 7}
                )
            ),
            rac.ERROR_MALFORMED,
        )


class UnsupportedClassificationTests(unittest.TestCase):
    def test_unsupported_value_rejected(self):
        self.assertEqual(
            err_code(
                lambda: rac.normalize(
                    {"classification": "bogus", "resolved_path": "a"}
                )
            ),
            rac.ERROR_INVALID_VALUE,
        )

    def test_unsupported_legacy_value_rejected(self):
        self.assertEqual(
            err_code(lambda: rac.normalize({"kind": "bogus", "resolved": "a"})),
            rac.ERROR_INVALID_VALUE,
        )


class NullabilityInvariantTests(unittest.TestCase):
    def test_verified_cannot_be_null(self):
        self.assertEqual(
            err_code(
                lambda: rac.normalize(
                    {"classification": "verified", "resolved_path": None}
                )
            ),
            rac.ERROR_INVALID_VALUE,
        )

    def test_tampered_cannot_be_null(self):
        self.assertEqual(
            err_code(
                lambda: rac.normalize(
                    {"classification": "tampered", "resolved_path": None}
                )
            ),
            rac.ERROR_INVALID_VALUE,
        )

    def test_missing_may_be_null(self):
        result = rac.normalize(
            {"classification": "missing", "resolved_path": None}
        )
        self.assertIsNone(result["resolved_path"])

    def test_unknown_may_be_null(self):
        result = rac.normalize(
            {"classification": "unknown", "resolved_path": None}
        )
        self.assertIsNone(result["resolved_path"])


class SerializationTests(unittest.TestCase):
    def test_canonical_serialization(self):
        normalized = rac.normalize(
            {"kind": "verified", "resolved": "dist/app.wasm"}
        )
        out = rac.serialize_canonical(normalized)
        self.assertEqual(
            out, {"classification": "verified", "resolved_path": "dist/app.wasm"}
        )

    def test_legacy_compatible_serialization(self):
        normalized = rac.normalize(
            {"classification": "verified", "resolved_path": "dist/app.wasm"}
        )
        out = rac.serialize_compatible(normalized)
        self.assertEqual(out["classification"], "verified")
        self.assertEqual(out["resolved_path"], "dist/app.wasm")
        self.assertEqual(out["kind"], "verified")
        self.assertEqual(out["resolved"], "dist/app.wasm")

    def test_compatible_alias_matches_canonical(self):
        normalized = rac.normalize(
            {"classification": "tampered", "resolved_path": "p"}
        )
        out = rac.serialize_compatible(normalized)
        self.assertEqual(out["kind"], out["classification"])
        self.assertEqual(out["resolved"], out["resolved_path"])


class ErrorDeterminismTests(unittest.TestCase):
    def test_same_bad_input_same_error_twice(self):
        bad = {"classification": "verified", "kind": "tampered",
               "resolved_path": "a"}
        self.assertEqual(err_code(lambda: rac.normalize(bad)),
                         err_code(lambda: rac.normalize(bad)))

    def test_error_message_stable(self):
        messages = []
        for _ in range(2):
            try:
                rac.normalize({"classification": "bogus", "resolved_path": "a"})
            except rac.ContractError as exc:
                messages.append(exc.to_dict())
        self.assertEqual(messages[0], messages[1])


class NormalizeStrictTests(unittest.TestCase):
    def test_extra_field_rejected(self):
        self.assertEqual(
            err_code(
                lambda: rac.normalize_strict(
                    {"classification": "verified", "resolved_path": "a",
                     "surprise": 1}
                )
            ),
            rac.ERROR_MALFORMED,
        )

    def test_clean_input_accepted(self):
        result = rac.normalize_strict(
            {"classification": "verified", "resolved_path": "a"}
        )
        self.assertEqual(result["classification"], "verified")


class CliTests(unittest.TestCase):
    def test_cli_canonical(self):
        code, out = run_cli(
            json.dumps({"kind": "verified", "resolved": "dist/app.wasm"})
        )
        self.assertEqual(code, 0)
        self.assertEqual(out["classification"], "verified")
        self.assertEqual(out["resolved_path"], "dist/app.wasm")

    def test_cli_error_exit_nonzero(self):
        code, out = run_cli(
            json.dumps({"classification": "bogus", "resolved_path": "a"})
        )
        self.assertNotEqual(code, 0)
        self.assertEqual(out["error"]["code"], rac.ERROR_INVALID_VALUE)

    def test_cli_invalid_json(self):
        code, out = run_cli("{not json")
        self.assertNotEqual(code, 0)
        self.assertEqual(out["error"]["code"], rac.ERROR_MALFORMED)


class DesignMergeUntouchedTests(unittest.TestCase):
    """The design-merge classification in logos_branches.clj is a different
    domain. This module must not reference or reuse its fields.

    We assert only that the contract module carries no dependency on the
    design-merge classification path/namespace, i.e. it is self-contained.
    """

    def test_module_does_not_import_design_merge_namespace(self):
        # The module may mention the design-merge domain in prose to document
        # the separation, but it must not import or load it.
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
