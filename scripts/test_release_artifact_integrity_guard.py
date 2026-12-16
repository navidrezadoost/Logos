#!/usr/bin/env python3
"""Tests for scripts/release-artifact-integrity-guard.py (P0-050-R1).

Run with:

    python3 scripts/test_release_artifact_integrity_guard.py

Deterministic, non-Docker, synthetic fixtures only. No external release
assets are downloaded and no production digest pins are modified.

Covers the acceptance matrix:

  1. Valid artifact with matching trusted SHA-256.
  2. Missing artifact.
  3. Modified artifact with digest mismatch.
  4. Untrusted metadata falsely declaring verified.
  5. Missing expected digest.
  6. Malformed expected digest.
  7. Unsupported classification.
  8. Conflicting canonical and legacy aliases.
  9. Duplicate JSON keys.
 10. Empty and invalid paths.
 11. Directory traversal.
 12. Unauthorized absolute path.
 13. Symlink escape.
 14. Directory instead of regular file.
 15. Unreadable or otherwise inaccessible artifact.
 16. Deterministic failure output and nonzero CLI exit status.
 17. Legacy alias compatibility without weakening integrity requirements.
 18. Regression coverage for the existing P0-052 contract.
"""

import hashlib
import importlib.machinery
import importlib.util
import json
import os
import pathlib
import shutil
import stat
import subprocess
import sys
import tempfile
import unittest

sys.dont_write_bytecode = True

SCRIPTS_DIR = pathlib.Path(__file__).resolve().parent
GUARD_PATH = SCRIPTS_DIR / "release-artifact-integrity-guard.py"
CONTRACT_PATH = SCRIPTS_DIR / "release-artifact-contract.py"
CONTRACT_TEST_PATH = SCRIPTS_DIR / "test_release_artifact_contract.py"


def _load(name, path):
    loader = importlib.machinery.SourceFileLoader(name, str(path))
    spec = importlib.util.spec_from_loader(name, loader)
    module = importlib.util.module_from_spec(spec)
    loader.exec_module(module)
    return module


guard = _load("release_artifact_integrity_guard_helper", GUARD_PATH)
contract = _load("release_artifact_contract_for_guard", CONTRACT_PATH)


def sha256_hex(data):
    return hashlib.sha256(data).hexdigest()


def digest_token(data):
    return "sha256:" + sha256_hex(data)


class GuardFixture:
    """A temporary authorized root with synthetic artifacts.

    Every test owns its own directory; the directory is removed afterwards.
    """

    def __init__(self):
        self.root = tempfile.mkdtemp(prefix="logos-p050-")
        self._outside = tempfile.mkdtemp(prefix="logos-p050-outside-")
        self.addCleanup_cleanup = None

    def cleanup(self):
        for path in (self.root, self._outside):
            try:
                shutil.rmtree(path, ignore_errors=True)
            except OSError:
                pass

    def write(self, relative_path, data=b"artifact-bytes"):
        target = os.path.join(self.root, relative_path)
        parent = os.path.dirname(target)
        if parent:
            os.makedirs(parent, exist_ok=True)
        with open(target, "wb") as handle:
            handle.write(data)
        return digest_token(data)

    def path(self, relative_path):
        return os.path.join(self.root, relative_path)

    def outside_path(self, name="outside.bin"):
        target = os.path.join(self._outside, name)
        with open(target, "wb") as handle:
            handle.write(b"outside-bytes")
        return target, digest_token(b"outside-bytes")


class GuardTestCase(unittest.TestCase):
    def setUp(self):
        self.fx = GuardFixture()
        self.addCleanup(self.fx.cleanup)


# --------------------------------------------------------------------------
# 1. Valid artifact with matching trusted SHA-256
# --------------------------------------------------------------------------

class ValidArtifactTests(GuardTestCase):
    def test_matching_digest_is_accepted(self):
        expected = self.fx.write("dist/app.wasm", b"valid-artifact")
        result = guard.verify_artifact(
            {"classification": "verified", "resolved_path": "dist/app.wasm"},
            {"dist/app.wasm": expected},
            self.fx.root,
        )
        self.assertIsInstance(result, guard.VerifiedArtifact)
        self.assertEqual(result.classification, "verified")
        self.assertEqual(result.resolved_path, "dist/app.wasm")
        self.assertEqual(result.digest, expected)
        self.assertEqual(result.expected_digest, expected)

    def test_accepted_result_serializes_verified_status(self):
        expected = self.fx.write("a.bin")
        result = guard.verify_artifact(
            {"classification": "verified", "resolved_path": "a.bin"},
            {"a.bin": expected},
            self.fx.root,
        )
        out = result.to_dict()
        self.assertEqual(out["status"], "verified")
        self.assertEqual(out["domain"], guard.INTEGRITY_DOMAIN)
        self.assertEqual(out["guard_version"], guard.GUARD_SCHEMA_VERSION)
        self.assertEqual(out["digest"], expected)

    def test_bare_hex_expected_digest_is_accepted(self):
        expected = self.fx.write("a.bin")
        result = guard.verify_artifact(
            {"classification": "verified", "resolved_path": "a.bin"},
            {"a.bin": sha256_hex(b"artifact-bytes")},
            self.fx.root,
        )
        self.assertEqual(result.digest, expected)

    def test_verified_artifact_is_immutable(self):
        expected = self.fx.write("a.bin")
        result = guard.verify_artifact(
            {"classification": "verified", "resolved_path": "a.bin"},
            {"a.bin": expected},
            self.fx.root,
        )
        with self.assertRaises(AttributeError):
            result.digest = "tampered"
        with self.assertRaises(AttributeError):
            result.resolved_path = "other.bin"


# --------------------------------------------------------------------------
# 2. Missing artifact
# --------------------------------------------------------------------------

class MissingArtifactTests(GuardTestCase):
    def test_missing_artifact_is_rejected(self):
        self.fx.write("present.bin")
        digest = "sha256:" + ("aa" * 32)
        with self.assertRaises(guard.GuardError) as ctx:
            guard.verify_artifact(
                {"classification": "verified", "resolved_path": "absent.bin"},
                {"absent.bin": digest},
                self.fx.root,
            )
        self.assertEqual(ctx.exception.code, guard.ERROR_NOT_FOUND)

    def test_absent_artifact_with_expected_digest_is_rejected(self):
        digest = "sha256:" + ("ab" * 32)
        with self.assertRaises(guard.GuardError) as ctx:
            guard.verify_artifact(
                {"classification": "verified", "resolved_path": "nope.bin"},
                {"nope.bin": digest},
                self.fx.root,
            )
        self.assertEqual(ctx.exception.code, guard.ERROR_NOT_FOUND)


# --------------------------------------------------------------------------
# 3. Modified artifact with digest mismatch
# --------------------------------------------------------------------------

class TamperedArtifactTests(GuardTestCase):
    def test_modified_artifact_is_rejected(self):
        expected = self.fx.write("a.bin", b"original")
        self.fx.write("a.bin", b"tampered")
        with self.assertRaises(guard.GuardError) as ctx:
            guard.verify_artifact(
                {"classification": "verified", "resolved_path": "a.bin"},
                {"a.bin": expected},
                self.fx.root,
            )
        self.assertEqual(ctx.exception.code, guard.ERROR_DIGEST_MISMATCH)

    def test_digest_mismatch_is_never_a_warning(self):
        expected = self.fx.write("a.bin", b"original")
        self.fx.write("a.bin", b"modified")
        with self.assertRaises(guard.GuardError):
            guard.verify_artifact(
                {"classification": "verified", "resolved_path": "a.bin"},
                {"a.bin": expected},
                self.fx.root,
            )


# --------------------------------------------------------------------------
# 4. Untrusted metadata falsely declaring verified
# --------------------------------------------------------------------------

class UntrustedMetadataTests(GuardTestCase):
    def test_verified_claim_without_matching_artifact_fails(self):
        # No file exists at all, yet the payload declares verified.
        digest = "sha256:" + ("00" * 32)
        with self.assertRaises(guard.GuardError) as ctx:
            guard.verify_artifact(
                {"classification": "verified", "resolved_path": "ghost.bin"},
                {"ghost.bin": digest},
                self.fx.root,
            )
        self.assertEqual(ctx.exception.code, guard.ERROR_NOT_FOUND)

    def test_verified_claim_with_wrong_digest_fails(self):
        self.fx.write("a.bin", b"actual")
        wrong = "sha256:" + ("11" * 32)
        with self.assertRaises(guard.GuardError) as ctx:
            guard.verify_artifact(
                {"classification": "verified", "resolved_path": "a.bin"},
                {"a.bin": wrong},
                self.fx.root,
            )
        self.assertEqual(ctx.exception.code, guard.ERROR_DIGEST_MISMATCH)

    def test_metadata_declaring_verified_is_not_proof(self):
        # The payload is a complete, valid `verified` contract payload.
        payload = {"classification": "verified", "resolved_path": "a.bin"}
        self.assertEqual(
            contract.normalize_strict(payload).classification, "verified"
        )
        with self.assertRaises(guard.GuardError):
            guard.verify_artifact(
                payload, {"a.bin": "sha256:" + ("22" * 32)}, self.fx.root
            )

    def test_verified_claim_does_not_trust_payload_digest(self):
        # A digest embedded in the payload is not authoritative: the strict
        # contract boundary rejects the unknown field outright.
        expected = self.fx.write("a.bin", b"actual")
        with self.assertRaises(guard.GuardError) as ctx:
            guard.verify_artifact(
                {"classification": "verified", "resolved_path": "a.bin",
                 "digest": expected},
                {"a.bin": expected},
                self.fx.root,
            )
        self.assertEqual(ctx.exception.code, contract.ERROR_MALFORMED)


# --------------------------------------------------------------------------
# 5. Missing expected digest
# --------------------------------------------------------------------------

class MissingExpectedDigestTests(GuardTestCase):
    def test_registry_missing_artifact_entry(self):
        self.fx.write("a.bin")
        with self.assertRaises(guard.GuardError) as ctx:
            guard.verify_artifact(
                {"classification": "verified", "resolved_path": "a.bin"},
                {"other.bin": "sha256:" + ("aa" * 32)},
                self.fx.root,
            )
        self.assertEqual(ctx.exception.code, guard.ERROR_MISSING_DIGEST)

    def test_empty_registry(self):
        self.fx.write("a.bin")
        with self.assertRaises(guard.GuardError) as ctx:
            guard.verify_artifact(
                {"classification": "verified", "resolved_path": "a.bin"},
                {},
                self.fx.root,
            )
        self.assertEqual(ctx.exception.code, guard.ERROR_MISSING_DIGEST)

    def test_null_registry(self):
        self.fx.write("a.bin")
        with self.assertRaises(guard.GuardError) as ctx:
            guard.verify_artifact(
                {"classification": "verified", "resolved_path": "a.bin"},
                None,
                self.fx.root,
            )
        self.assertEqual(ctx.exception.code, guard.ERROR_MISSING_DIGEST)

    def test_registry_value_none(self):
        self.fx.write("a.bin")
        with self.assertRaises(guard.GuardError) as ctx:
            guard.verify_artifact(
                {"classification": "verified", "resolved_path": "a.bin"},
                {"a.bin": None},
                self.fx.root,
            )
        self.assertEqual(ctx.exception.code, guard.ERROR_MISSING_DIGEST)

    def test_registry_key_exactness_is_required(self):
        self.fx.write("a.bin")
        with self.assertRaises(guard.GuardError):
            guard.verify_artifact(
                {"classification": "verified", "resolved_path": "a.bin"},
                {"./a.bin": "sha256:" + ("aa" * 32)},
                self.fx.root,
            )


# --------------------------------------------------------------------------
# 6. Malformed expected digest
# --------------------------------------------------------------------------

class MalformedExpectedDigestTests(GuardTestCase):
    def setUp(self):
        super().setUp()
        self.fx.write("a.bin")

    def _assert_malformed(self, value):
        with self.assertRaises(guard.GuardError) as ctx:
            guard.verify_artifact(
                {"classification": "verified", "resolved_path": "a.bin"},
                {"a.bin": value},
                self.fx.root,
            )
        self.assertEqual(ctx.exception.code, guard.ERROR_MALFORMED_DIGEST)

    def test_wrong_length(self):
        self._assert_malformed("sha256:" + "a" * 63)

    def test_uppercase_hex_rejected(self):
        self._assert_malformed("sha256:" + "A" * 64)

    def test_non_hex_characters(self):
        self._assert_malformed("sha256:" + "z" * 64)

    def test_wrong_algorithm(self):
        self._assert_malformed("sha512:" + "a" * 64)

    def test_wrong_type_int(self):
        self._assert_malformed(1234)

    def test_whitespace_padded_digest(self):
        self._assert_malformed("sha256:" + "a" * 64 + " ")

    def test_nul_in_digest(self):
        self._assert_malformed("sha256:" + "a" * 64 + "\x00")

    def test_empty_string(self):
        self._assert_missing("")

    def test_whitespace_only(self):
        self._assert_missing("   ")

    def _assert_missing(self, value):
        with self.assertRaises(guard.GuardError) as ctx:
            guard.verify_artifact(
                {"classification": "verified", "resolved_path": "a.bin"},
                {"a.bin": value},
                self.fx.root,
            )
        self.assertEqual(ctx.exception.code, guard.ERROR_MISSING_DIGEST)


# --------------------------------------------------------------------------
# 7. Unsupported classification
# --------------------------------------------------------------------------

class UnsupportedClassificationTests(GuardTestCase):
    def test_tampered_classification_rejected(self):
        self.fx.write("a.bin")
        with self.assertRaises(guard.GuardError) as ctx:
            guard.verify_artifact(
                {"classification": "tampered", "resolved_path": "a.bin"},
                {"a.bin": "sha256:" + ("aa" * 32)},
                self.fx.root,
            )
        self.assertEqual(
            ctx.exception.code, guard.ERROR_UNSUPPORTED_CLASSIFICATION
        )

    def test_missing_classification_with_null_path_rejected(self):
        with self.assertRaises(guard.GuardError) as ctx:
            guard.verify_artifact(
                {"classification": "missing", "resolved_path": None},
                {},
                self.fx.root,
            )
        self.assertEqual(
            ctx.exception.code, guard.ERROR_UNSUPPORTED_CLASSIFICATION
        )

    def test_unknown_classification_with_null_path_rejected(self):
        with self.assertRaises(guard.GuardError) as ctx:
            guard.verify_artifact(
                {"classification": "unknown", "resolved_path": None},
                {},
                self.fx.root,
            )
        self.assertEqual(
            ctx.exception.code, guard.ERROR_UNSUPPORTED_CLASSIFICATION
        )

    def test_bogus_classification_rejected_by_contract(self):
        with self.assertRaises(guard.GuardError) as ctx:
            guard.verify_artifact(
                {"classification": "bogus", "resolved_path": "a.bin"},
                {},
                self.fx.root,
            )
        self.assertEqual(ctx.exception.code, contract.ERROR_INVALID_VALUE)


# --------------------------------------------------------------------------
# 8. Conflicting canonical and legacy aliases
# --------------------------------------------------------------------------

class AliasConflictTests(GuardTestCase):
    def test_conflicting_classification_aliases(self):
        self.fx.write("a.bin")
        with self.assertRaises(guard.GuardError) as ctx:
            guard.verify_artifact(
                {"classification": "verified", "kind": "tampered",
                 "resolved_path": "a.bin"},
                {"a.bin": "sha256:" + ("aa" * 32)},
                self.fx.root,
            )
        self.assertEqual(ctx.exception.code, contract.ERROR_CONFLICT)

    def test_conflicting_path_aliases(self):
        self.fx.write("a.bin")
        with self.assertRaises(guard.GuardError) as ctx:
            guard.verify_artifact(
                {"classification": "verified", "resolved_path": "a.bin",
                 "resolved": "b.bin"},
                {"a.bin": "sha256:" + ("aa" * 32)},
                self.fx.root,
            )
        self.assertEqual(ctx.exception.code, contract.ERROR_CONFLICT)


# --------------------------------------------------------------------------
# 9. Duplicate JSON keys
# --------------------------------------------------------------------------

class DuplicateJsonKeyTests(GuardTestCase):
    def test_duplicate_keys_rejected(self):
        text = ('{"classification": "verified", '
                '"classification": "tampered", "resolved_path": "a.bin"}')
        with self.assertRaises(guard.GuardError) as ctx:
            guard.verify_payload_json(
                text, {}, self.fx.root
            )
        self.assertEqual(ctx.exception.code, contract.ERROR_DUPLICATE)

    def test_duplicate_legacy_keys_rejected(self):
        text = ('{"kind": "verified", "kind": "verified", '
                '"resolved": "a.bin"}')
        with self.assertRaises(guard.GuardError) as ctx:
            guard.verify_payload_json(text, {}, self.fx.root)
        self.assertEqual(ctx.exception.code, contract.ERROR_DUPLICATE)

    def test_invalid_json_rejected(self):
        with self.assertRaises(guard.GuardError) as ctx:
            guard.verify_payload_json("{not json", {}, self.fx.root)
        self.assertEqual(ctx.exception.code, contract.ERROR_MALFORMED)

    def test_nan_constant_rejected(self):
        text = '{"classification": "verified", "resolved_path": NaN}'
        with self.assertRaises(guard.GuardError) as ctx:
            guard.verify_payload_json(text, {}, self.fx.root)
        self.assertEqual(ctx.exception.code, contract.ERROR_MALFORMED)


# --------------------------------------------------------------------------
# 10. Empty and invalid paths
# --------------------------------------------------------------------------

class InvalidPathTests(GuardTestCase):
    def test_empty_path_rejected_by_contract(self):
        with self.assertRaises(guard.GuardError) as ctx:
            guard.verify_artifact(
                {"classification": "verified", "resolved_path": ""},
                {},
                self.fx.root,
            )
        self.assertEqual(ctx.exception.code, contract.ERROR_INVALID_VALUE)

    def test_whitespace_path_rejected_by_contract(self):
        with self.assertRaises(guard.GuardError) as ctx:
            guard.verify_artifact(
                {"classification": "verified", "resolved_path": "   "},
                {},
                self.fx.root,
            )
        self.assertEqual(ctx.exception.code, contract.ERROR_INVALID_VALUE)

    def test_nul_path_rejected_by_contract(self):
        with self.assertRaises(guard.GuardError) as ctx:
            guard.verify_artifact(
                {"classification": "verified", "resolved_path": "a\x00b"},
                {},
                self.fx.root,
            )
        self.assertEqual(ctx.exception.code, contract.ERROR_INVALID_VALUE)

    def test_null_path_rejected(self):
        with self.assertRaises(guard.GuardError) as ctx:
            guard.verify_artifact(
                {"classification": "verified", "resolved_path": None},
                {},
                self.fx.root,
            )
        self.assertEqual(ctx.exception.code, contract.ERROR_INVALID_VALUE)

    def test_empty_segment_path_rejected(self):
        with self.assertRaises(guard.GuardError) as ctx:
            guard.verify_artifact(
                {"classification": "verified",
                 "resolved_path": "dist//app.bin"},
                {},
                self.fx.root,
            )
        self.assertEqual(ctx.exception.code, guard.ERROR_PATH_REJECTED)


# --------------------------------------------------------------------------
# 11. Directory traversal
# --------------------------------------------------------------------------

class TraversalTests(GuardTestCase):
    def test_parent_segment_rejected(self):
        self.fx.write("a.bin")
        with self.assertRaises(guard.GuardError) as ctx:
            guard.verify_artifact(
                {"classification": "verified",
                 "resolved_path": "../a.bin"},
                {"../a.bin": "sha256:" + ("aa" * 32)},
                self.fx.root,
            )
        self.assertEqual(ctx.exception.code, guard.ERROR_OUTSIDE_ROOT)

    def test_nested_traversal_rejected(self):
        with self.assertRaises(guard.GuardError) as ctx:
            guard.verify_artifact(
                {"classification": "verified",
                 "resolved_path": "dist/../../outside.bin"},
                {},
                self.fx.root,
            )
        self.assertEqual(ctx.exception.code, guard.ERROR_OUTSIDE_ROOT)

    def test_traversal_to_existing_outside_file_rejected(self):
        outside, digest = self.fx.outside_path()
        relative = os.path.relpath(outside, self.fx.root)
        with self.assertRaises(guard.GuardError) as ctx:
            guard.verify_artifact(
                {"classification": "verified", "resolved_path": relative},
                {relative: digest},
                self.fx.root,
            )
        self.assertEqual(ctx.exception.code, guard.ERROR_OUTSIDE_ROOT)


# --------------------------------------------------------------------------
# 12. Unauthorized absolute path
# --------------------------------------------------------------------------

class AbsolutePathTests(GuardTestCase):
    def test_absolute_path_rejected(self):
        expected = self.fx.write("a.bin")
        with self.assertRaises(guard.GuardError) as ctx:
            guard.verify_artifact(
                {"classification": "verified",
                 "resolved_path": self.fx.path("a.bin")},
                {self.fx.path("a.bin"): expected},
                self.fx.root,
            )
        self.assertEqual(ctx.exception.code, guard.ERROR_OUTSIDE_ROOT)

    def test_root_itself_as_path_rejected(self):
        with self.assertRaises(guard.GuardError) as ctx:
            guard.verify_artifact(
                {"classification": "verified", "resolved_path": "."},
                {".": "sha256:" + ("aa" * 32)},
                self.fx.root,
            )
        self.assertEqual(ctx.exception.code, guard.ERROR_NOT_REGULAR_FILE)


# --------------------------------------------------------------------------
# 13. Symlink escape
# --------------------------------------------------------------------------

class SymlinkEscapeTests(GuardTestCase):
    def test_symlink_to_outside_file_rejected(self):
        outside, digest = self.fx.outside_path()
        link = self.fx.path("escape.bin")
        os.symlink(outside, link)
        with self.assertRaises(guard.GuardError) as ctx:
            guard.verify_artifact(
                {"classification": "verified", "resolved_path": "escape.bin"},
                {"escape.bin": digest},
                self.fx.root,
            )
        self.assertEqual(ctx.exception.code, guard.ERROR_SYMLINK_ESCAPE)

    def test_relative_symlink_escape_rejected(self):
        os.symlink("../outside.bin", os.path.join(self.fx.root, "rel.bin"))
        with self.assertRaises(guard.GuardError) as ctx:
            guard.verify_artifact(
                {"classification": "verified", "resolved_path": "rel.bin"},
                {"rel.bin": "sha256:" + ("aa" * 32)},
                self.fx.root,
            )
        self.assertEqual(ctx.exception.code, guard.ERROR_SYMLINK_ESCAPE)

    def test_symlink_inside_root_is_allowed_when_it_stays_inside(self):
        expected = self.fx.write("target.bin", b"inside")
        os.symlink(self.fx.path("target.bin"), self.fx.path("link.bin"))
        result = guard.verify_artifact(
            {"classification": "verified", "resolved_path": "link.bin"},
            {"link.bin": expected},
            self.fx.root,
        )
        self.assertEqual(result.digest, expected)

    def test_intermediate_symlink_directory_escape_rejected(self):
        outside_dir = os.path.dirname(self.fx.outside_path()[0])
        os.symlink(outside_dir, self.fx.path("dirlink"))
        with self.assertRaises(guard.GuardError) as ctx:
            guard.verify_artifact(
                {"classification": "verified",
                 "resolved_path": "dirlink/outside.bin"},
                {"dirlink/outside.bin": "sha256:" + ("aa" * 32)},
                self.fx.root,
            )
        self.assertEqual(ctx.exception.code, guard.ERROR_SYMLINK_ESCAPE)

    def test_sibling_prefix_directory_is_not_inside_root(self):
        # A sibling named <root>2 must not be accepted by a naive prefix check.
        base = tempfile.mkdtemp(prefix="logos-p050-prefix-")
        self.addCleanup(shutil.rmtree, base, True)
        root = os.path.join(base, "abc")
        sibling = os.path.join(base, "abcd")
        os.mkdir(root)
        os.mkdir(sibling)
        with open(os.path.join(sibling, "x.bin"), "wb") as handle:
            handle.write(b"x")
        with self.assertRaises(guard.GuardError) as ctx:
            guard.verify_artifact(
                {"classification": "verified", "resolved_path": "x.bin"},
                {"x.bin": "sha256:" + ("aa" * 32)},
                root,
            )
        self.assertEqual(ctx.exception.code, guard.ERROR_NOT_FOUND)


# --------------------------------------------------------------------------
# 14. Directory instead of regular file
# --------------------------------------------------------------------------

class DirectoryArtifactTests(GuardTestCase):
    def test_directory_rejected(self):
        os.makedirs(self.fx.path("dist"))
        with self.assertRaises(guard.GuardError) as ctx:
            guard.verify_artifact(
                {"classification": "verified", "resolved_path": "dist"},
                {"dist": "sha256:" + ("aa" * 32)},
                self.fx.root,
            )
        self.assertEqual(ctx.exception.code, guard.ERROR_NOT_REGULAR_FILE)

    def test_fifo_rejected(self):
        fifo_path = self.fx.path("pipe.bin")
        os.mkfifo(fifo_path)
        with self.assertRaises(guard.GuardError) as ctx:
            guard.verify_artifact(
                {"classification": "verified", "resolved_path": "pipe.bin"},
                {"pipe.bin": "sha256:" + ("aa" * 32)},
                self.fx.root,
            )
        self.assertEqual(ctx.exception.code, guard.ERROR_NOT_REGULAR_FILE)


# --------------------------------------------------------------------------
# 15. Unreadable or otherwise inaccessible artifact
# --------------------------------------------------------------------------

class UnreadableArtifactTests(GuardTestCase):
    def test_unreadable_file_rejected(self):
        expected = self.fx.write("secret.bin", b"secret")
        os.chmod(self.fx.path("secret.bin"), 0)
        if os.geteuid() == 0:
            self.skipTest("running as root: chmod 0 does not deny read")
        try:
            with self.assertRaises(guard.GuardError) as ctx:
                guard.verify_artifact(
                    {"classification": "verified",
                     "resolved_path": "secret.bin"},
                    {"secret.bin": expected},
                    self.fx.root,
                )
            self.assertEqual(ctx.exception.code, guard.ERROR_UNREADABLE)
        finally:
            os.chmod(self.fx.path("secret.bin"), stat.S_IRUSR | stat.S_IWUSR)


# --------------------------------------------------------------------------
# 15b. Shared verifier inputs: root, registry and path null
# --------------------------------------------------------------------------

class VerifierInputTests(GuardTestCase):
    def test_missing_root_rejected(self):
        expected = self.fx.write("a.bin")
        with self.assertRaises(guard.GuardError) as ctx:
            guard.verify_artifact(
                {"classification": "verified", "resolved_path": "a.bin"},
                {"a.bin": expected},
                None,
            )
        self.assertEqual(ctx.exception.code, guard.ERROR_MISSING_ROOT)

    def test_relative_root_rejected(self):
        expected = self.fx.write("a.bin")
        with self.assertRaises(guard.GuardError) as ctx:
            guard.verify_artifact(
                {"classification": "verified", "resolved_path": "a.bin"},
                {"a.bin": expected},
                "relative/root",
            )
        self.assertEqual(ctx.exception.code, guard.ERROR_ROOT_INVALID)

    def test_empty_root_rejected(self):
        with self.assertRaises(guard.GuardError) as ctx:
            guard.verify_artifact(
                {"classification": "verified", "resolved_path": "a.bin"},
                {"a.bin": "sha256:" + ("aa" * 32)},
                "",
            )
        self.assertEqual(ctx.exception.code, guard.ERROR_ROOT_INVALID)

    def test_root_that_is_a_file_rejected(self):
        expected = self.fx.write("a.bin")
        with self.assertRaises(guard.GuardError) as ctx:
            guard.verify_artifact(
                {"classification": "verified", "resolved_path": "a.bin"},
                {"a.bin": expected},
                self.fx.path("a.bin"),
            )
        self.assertEqual(ctx.exception.code, guard.ERROR_ROOT_INVALID)

    def test_nonexistent_root_rejected(self):
        with self.assertRaises(guard.GuardError) as ctx:
            guard.verify_artifact(
                {"classification": "verified", "resolved_path": "a.bin"},
                {"a.bin": "sha256:" + ("aa" * 32)},
                os.path.join(self.fx.root, "does-not-exist"),
            )
        self.assertEqual(ctx.exception.code, guard.ERROR_ROOT_INVALID)

    def test_null_path_rejected_as_missing_path(self):
        # The contract rejects a null resolved_path first (contract code); the
        # guard-level missing-path check keeps a deterministic fallback for
        # callers that bypass the contract boundary.
        with self.assertRaises(guard.GuardError) as ctx:
            guard._normalize_artifact_path(None)
        self.assertEqual(ctx.exception.code, guard.ERROR_MISSING_PATH)

    def test_any_malformed_entry_rejects_whole_registry(self):
        # One bad entry rejects the whole registry, so a caller cannot ignore
        # the error and fall back to the remaining entries.
        with self.assertRaises(guard.GuardError) as ctx:
            guard.validate_expected_digests(
                {
                    "a.bin": "sha256:" + ("aa" * 32),
                    "b.bin": "not-a-digest",
                }
            )
        self.assertEqual(ctx.exception.code, guard.ERROR_MALFORMED_DIGEST)

    def test_invalid_key_in_expected_digests_rejected(self):
        with self.assertRaises(guard.GuardError) as ctx:
            guard.validate_expected_digests({"": "sha256:" + ("aa" * 32)})
        self.assertEqual(ctx.exception.code, guard.ERROR_MALFORMED_DIGEST)

    def test_expected_digests_non_mapping_rejected(self):
        with self.assertRaises(guard.GuardError) as ctx:
            guard.validate_expected_digests(["not-a-mapping"])
        self.assertEqual(ctx.exception.code, guard.ERROR_MISSING_DIGEST)

    def test_both_digest_forms_are_equivalent(self):
        # The canonical and bare-hex forms of the same digest agree after
        # validation: the registry may use either form.
        hex_value = sha256_hex(b"artifact-bytes")
        validated = guard.validate_expected_digests(
            {"a.bin": hex_value, "b.bin": "sha256:" + hex_value}
        )
        self.assertEqual(validated["a.bin"], validated["b.bin"])


# --------------------------------------------------------------------------
# 16. Deterministic failure output and nonzero CLI exit status
# --------------------------------------------------------------------------

class CliTests(GuardTestCase):
    def _cli(self, payload_text, expected, root=None):
        expected_file = os.path.join(self.fx.root, "_expected.json")
        with open(expected_file, "w", encoding="utf-8") as handle:
            json.dump(expected, handle)
        proc = subprocess.run(
            [
                "python3",
                str(GUARD_PATH),
                "verify",
                "--root",
                root if root is not None else self.fx.root,
                "--expected",
                expected_file,
            ],
            input=payload_text,
            capture_output=True,
            text=True,
        )
        out = proc.stdout.strip()
        return proc.returncode, (json.loads(out) if out else None)

    def test_cli_accepts_valid_artifact(self):
        expected = self.fx.write("a.bin")
        code, out = self._cli(
            json.dumps({"classification": "verified",
                        "resolved_path": "a.bin"}),
            {"a.bin": expected},
        )
        self.assertEqual(code, 0)
        self.assertEqual(out["status"], "verified")
        self.assertEqual(out["digest"], expected)

    def test_cli_rejects_mismatch_with_nonzero_exit(self):
        expected = self.fx.write("a.bin", b"one")
        self.fx.write("a.bin", b"two")
        code, out = self._cli(
            json.dumps({"classification": "verified",
                        "resolved_path": "a.bin"}),
            {"a.bin": expected},
        )
        self.assertNotEqual(code, 0)
        self.assertEqual(out["error"]["code"], guard.ERROR_DIGEST_MISMATCH)

    def test_cli_rejects_missing_artifact(self):
        code, out = self._cli(
            json.dumps({"classification": "verified",
                        "resolved_path": "missing.bin"}),
            {"missing.bin": "sha256:" + ("aa" * 32)},
        )
        self.assertNotEqual(code, 0)
        self.assertEqual(out["error"]["code"], guard.ERROR_NOT_FOUND)

    def test_cli_failure_output_is_deterministic(self):
        self.fx.write("a.bin", b"one")
        payload = json.dumps(
            {"classification": "verified", "resolved_path": "a.bin"}
        )
        first_code, first_out = self._cli(
            payload, {"a.bin": "sha256:" + ("aa" * 32)}
        )
        second_code, second_out = self._cli(
            payload, {"a.bin": "sha256:" + ("aa" * 32)}
        )
        self.assertNotEqual(first_code, 0)
        self.assertEqual(first_code, second_code)
        self.assertEqual(first_out, second_out)
        self.assertEqual(
            set(first_out["error"].keys()), {"code", "message", "field"}
        )

    def test_cli_rejects_malformed_json_with_nonzero_exit(self):
        code, out = self._cli("{not json", {})
        self.assertNotEqual(code, 0)
        self.assertEqual(out["error"]["code"], contract.ERROR_MALFORMED)

    def test_cli_version_subcommand(self):
        proc = subprocess.run(
            ["python3", str(GUARD_PATH), "version"],
            capture_output=True,
            text=True,
        )
        self.assertEqual(proc.returncode, 0)
        out = json.loads(proc.stdout.strip())
        self.assertEqual(out["guard_version"], guard.GUARD_SCHEMA_VERSION)
        self.assertEqual(out["contract_version"], contract.contract_version())

    def test_cli_usage_error_exits_two(self):
        proc = subprocess.run(
            ["python3", str(GUARD_PATH), "bogus"],
            capture_output=True,
            text=True,
        )
        self.assertEqual(proc.returncode, 2)


# --------------------------------------------------------------------------
# 17. Legacy alias compatibility without weakening integrity requirements
# --------------------------------------------------------------------------

class LegacyAliasTests(GuardTestCase):
    def test_legacy_aliases_still_require_matching_digest(self):
        expected = self.fx.write("a.bin")
        result = guard.verify_artifact(
            {"kind": "verified", "resolved": "a.bin"},
            {"a.bin": expected},
            self.fx.root,
        )
        self.assertEqual(result.classification, "verified")
        self.assertEqual(result.digest, expected)

    def test_legacy_aliases_do_not_bypass_digest_check(self):
        self.fx.write("a.bin", b"one")
        with self.assertRaises(guard.GuardError) as ctx:
            guard.verify_artifact(
                {"kind": "verified", "resolved": "a.bin"},
                {"a.bin": "sha256:" + ("aa" * 32)},
                self.fx.root,
            )
        self.assertEqual(ctx.exception.code, guard.ERROR_DIGEST_MISMATCH)

    def test_legacy_alias_with_containment_escape_rejected(self):
        with self.assertRaises(guard.GuardError) as ctx:
            guard.verify_artifact(
                {"kind": "verified", "resolved": "../a.bin"},
                {"../a.bin": "sha256:" + ("aa" * 32)},
                self.fx.root,
            )
        self.assertEqual(ctx.exception.code, guard.ERROR_OUTSIDE_ROOT)


# --------------------------------------------------------------------------
# 18. Regression coverage for the existing P0-052 contract
# --------------------------------------------------------------------------

class ContractRegressionTests(unittest.TestCase):
    def test_guard_uses_the_p0_052_contract_module(self):
        self.assertEqual(guard.contract.SCHEMA_VERSION, 1)
        self.assertEqual(guard.contract.DOMAIN, "release-artifact")

    def test_contract_normalization_is_unchanged_for_guard_payloads(self):
        normalized = guard.contract.normalize_strict(
            {"classification": "verified", "resolved_path": "a/b"}
        )
        self.assertEqual(normalized.classification, "verified")
        self.assertEqual(normalized.resolved_path, "a/b")

    def test_contract_rejects_unknown_fields_through_guard(self):
        with self.assertRaises(guard.GuardError) as ctx:
            guard.verify_artifact(
                {"classification": "verified", "resolved_path": "a.bin",
                 "extra": 1},
                {},
                "/nonexistent-root",
            )
        self.assertEqual(ctx.exception.code, contract.ERROR_MALFORMED)

    def test_p0_052_contract_test_suite_still_passes(self):
        proc = subprocess.run(
            ["python3", str(CONTRACT_TEST_PATH)],
            capture_output=True,
            text=True,
        )
        self.assertEqual(proc.returncode, 0, proc.stderr[-2000:])
        self.assertIn("Ran 57 tests", proc.stderr)


if __name__ == "__main__":
    unittest.main()
