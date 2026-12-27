"""Binding and failure-contract unit tests for the capability probe (mocked libraries do not replace real CEF verification)."""

import pathlib
import unittest
from unittest import mock

import probe_password_capabilities as probe


class PasswordCapabilityProbeTest(unittest.TestCase):
    def setUp(self):
        self.lock = {"targets": {"linux64": {"system": "linux", "target_cpu": "x64"}}}
        self.sha256 = "a" * 64
        self.api_hash = "c" * 40
        self.patches = [mock.patch.object(probe.platform, "system", return_value="Linux"),
                        mock.patch.object(probe.platform, "machine", return_value="x86_64"),
                        mock.patch.object(probe, "binary_architectures", return_value=["x64"]),
                        mock.patch.object(probe, "digest_file", return_value=self.sha256),
                        mock.patch.object(probe.ctypes, "CDLL")]
        self.mocks = [patch.start() for patch in self.patches]
        for patch in self.patches:
            self.addCleanup(patch.stop)
        self.library = self.mocks[-1].return_value
        self.library.cef_api_hash.return_value = self.api_hash.encode("ascii")
        self.library.cef_api_version.return_value = 999999
        self.library.cef_autofill_store_get_query_result_version.return_value = 2
        self.library.cef_autofill_store_get_mutation_result_version.return_value = 1

    def call(self):
        return probe.probe(pathlib.Path("unused-synthetic-root"), "linux64", self.lock, self.sha256, self.api_hash)

    def test_foreign_process_rejected_before_read_or_load(self):
        self.mocks[1].return_value = "aarch64"
        with self.assertRaisesRegex(ValueError, "process architecture"):
            self.call()
        self.mocks[3].assert_not_called()
        self.mocks[4].assert_not_called()

    def test_hash_mismatch_rejected_before_library_load(self):
        self.mocks[3].return_value = "b" * 64
        with self.assertRaisesRegex(ValueError, "SHA-256"):
            self.call()
        self.mocks[4].assert_not_called()

    def test_missing_mutation_export_does_not_pass_query_only(self):
        del self.library.cef_autofill_store_get_mutation_result_version
        with self.assertRaises(AttributeError):
            self.call()

    def test_wrong_mutation_capability_rejected(self):
        self.library.cef_autofill_store_get_mutation_result_version.return_value = 0
        with self.assertRaisesRegex(ValueError, "expected 1, got 0"):
            self.call()

    def assert_no_capability_calls(self):
        self.library.cef_autofill_store_get_query_result_version.assert_not_called()
        self.library.cef_autofill_store_get_mutation_result_version.assert_not_called()

    def test_unsupported_experimental_api_stops_before_capability_exports(self):
        self.library.cef_api_hash.return_value = None
        with self.assertRaisesRegex(ValueError, "platform hash"):
            self.call()
        self.assert_no_capability_calls()
        self.library.cef_api_version.assert_not_called()

    def test_different_api_layout_stops_before_capability_exports(self):
        self.library.cef_api_hash.return_value = b"d" * 40
        with self.assertRaisesRegex(ValueError, "platform hash"):
            self.call()
        self.assert_no_capability_calls()

    def test_old_configured_version_stops_before_capability_exports(self):
        self.library.cef_api_version.return_value = 15101
        with self.assertRaisesRegex(ValueError, "Failed to configure"):
            self.call()
        self.assert_no_capability_calls()

    def test_missing_api_negotiation_export_stops_before_capabilities(self):
        del self.library.cef_api_hash
        with self.assertRaises(AttributeError):
            self.call()
        self.assert_no_capability_calls()

    def test_api_hash_input_rejected_before_library_load(self):
        self.api_hash = "not-a-platform-hash"
        with self.assertRaisesRegex(ValueError, "40-character"):
            self.call()
        self.mocks[4].assert_not_called()

    def test_negotiation_precedes_experimental_calls(self):
        observed = []
        self.library.cef_api_hash.side_effect = lambda *args: observed.append(("hash", args)) or self.api_hash.encode("ascii")
        self.library.cef_api_version.side_effect = lambda: observed.append(("version", ())) or 999999
        self.library.cef_autofill_store_get_query_result_version.side_effect = lambda: observed.append(("query", ())) or 2
        self.library.cef_autofill_store_get_mutation_result_version.side_effect = lambda: observed.append(("mutation", ())) or 1
        self.call()
        self.assertEqual(observed, [("hash", (999999, 0)), ("version", ()), ("query", ()), ("mutation", ())])

    def test_matching_exports_report_only_measured_capabilities(self):
        result = self.call()
        self.assertEqual((result["queryResultVersion"], result["mutationResultVersion"]), (2, 1))
        self.assertEqual(result["binarySHA256"], self.sha256)
        self.assertEqual((result["apiVersion"], result["apiHash"]), (999999, self.api_hash))
        self.assertFalse(result["cefInitialized"])
        self.assertFalse(result["profileAccessed"])
        self.assertFalse(result["backendCompletionVerified"])
        self.assertFalse(result["persistenceVerified"])


if __name__ == "__main__":
    unittest.main()
