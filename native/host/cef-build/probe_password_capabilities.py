"""Read password result capability versions from a matching CEF library without initializing CEF or touching a profile."""

import argparse
import contextlib
import ctypes
import json
import os
import pathlib
import platform
import sys

from distribution import DEFAULT_LOCK, binary_architectures, binary_path, digest_file, read_lock


def probe(root, target, lock, expected_binary_sha256, expected_api_hash):
    if len(expected_api_hash) != 40 or any(c not in "0123456789abcdef" for c in expected_api_hash):
        raise ValueError("--api-hash must be a lowercase 40-character experimental API platform hash")
    spec = lock["targets"][target]
    system = platform.system().lower()
    cpu = {"arm64": "arm64", "aarch64": "arm64", "amd64": "x64",
           "x86_64": "x64", "x86": "x86", "i686": "x86"}.get(platform.machine().lower())
    if os.name == "nt" and ctypes.sizeof(ctypes.c_void_p) == 4:
        cpu = "x86"
    if system != spec["system"] or cpu != spec["target_cpu"]:
        raise ValueError("Capability probe must run on a matching target OS and process architecture")
    binary = binary_path(pathlib.Path(root).resolve(), target)
    if binary_architectures(binary) != [cpu]:
        raise ValueError("Target library architecture does not match the current probe process")
    actual_sha256 = digest_file(binary)
    if actual_sha256 != expected_binary_sha256:
        raise ValueError("Target library SHA-256 does not match the pinned artifact")

    # Resolve DLL dependencies only from the distribution's Release directory without modifying system PATH.
    with contextlib.ExitStack() as stack:
        if os.name == "nt":
            stack.enter_context(os.add_dll_directory(str(binary.parent)))
        library = ctypes.CDLL(str(binary))
        # Configure the experimental API first; CEF_API_REQUIRE_ADDED on new capability
        # exports triggers FATAL if unconfigured or on an older version. Never call them on hash mismatch.
        api_hash = library.cef_api_hash
        api_hash.argtypes = [ctypes.c_int, ctypes.c_int]
        api_hash.restype = ctypes.c_char_p
        api_version = library.cef_api_version
        api_version.argtypes = []
        api_version.restype = ctypes.c_int
        measured_hash = api_hash(999999, 0)
        if measured_hash is None or measured_hash.decode("ascii") != expected_api_hash:
            raise ValueError("Experimental API platform hash does not match the pinned headers")
        configured_version = api_version()
        if configured_version != 999999:
            raise ValueError("Failed to configure CEF experimental API: actual version %d" % configured_version)
        observed = {}
        for name, symbol, expected in (
                ("queryResultVersion", "cef_autofill_store_get_query_result_version", 2),
                ("mutationResultVersion", "cef_autofill_store_get_mutation_result_version", 1)):
            function = getattr(library, symbol)
            function.argtypes = []
            function.restype = ctypes.c_int
            observed[name] = function()
            if observed[name] != expected:
                raise ValueError("Library capability mismatch: %s expected %d, got %d" % (symbol, expected, observed[name]))
    return {"target": target, "binary": str(binary), "binarySHA256": actual_sha256,
            "apiVersion": configured_version, "apiHash": expected_api_hash,
            **observed, "cefInitialized": False, "profileAccessed": False,
            "backendCompletionVerified": False, "persistenceVerified": False}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=pathlib.Path, required=True)
    parser.add_argument("--target", required=True)
    parser.add_argument("--lock", type=pathlib.Path, default=DEFAULT_LOCK)
    parser.add_argument("--binary-sha256", required=True,
                        help="SHA-256 of the pinned full library binary (header or historical digests are not accepted)")
    parser.add_argument("--api-hash", required=True,
                        help="40-character target-platform hash from CEF_API_HASH_999999 in the matching generated headers")
    options = parser.parse_args()
    try:
        if len(options.binary_sha256) != 64 or any(c not in "0123456789abcdef" for c in options.binary_sha256):
            raise ValueError("--binary-sha256 must be a lowercase 64-character SHA-256 hex digest")
        result = probe(options.root, options.target, read_lock(options.lock), options.binary_sha256,
                       options.api_hash)
    except (OSError, ValueError, KeyError, AttributeError) as error:
        print(json.dumps({"success": False, "error": str(error)}, ensure_ascii=False), file=sys.stderr)
        return 1
    print(json.dumps({"success": True, **result}, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    sys.exit(main())
