"""Boundary validation for CEF build and fetch scripts; synthetic binaries do not replace real platform runtime verification."""

import argparse
import importlib.util
import io
import json
import pathlib
import os
import subprocess
import struct
import sys
import tarfile
import tempfile
import time
import unittest
from unittest import mock

import build
import distribution

fetch_spec = importlib.util.spec_from_file_location("fetch_cef", pathlib.Path(__file__).resolve().parent.parent / "fetch_cef.py")
fetch = importlib.util.module_from_spec(fetch_spec)
fetch_spec.loader.exec_module(fetch)


class ToolingTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.root = pathlib.Path(self.temporary.name)
        self.lock = distribution.read_lock()

    def tearDown(self):
        self.temporary.cleanup()

    def binary(self, target):
        spec = self.lock["targets"][target]
        cpu = spec["target_cpu"]
        if spec["system"] == "windows":
            value = bytearray(70)
            value[:2] = b"MZ"
            struct.pack_into("<I", value, 60, 64)
            value[64:68] = b"PE\0\0"
            struct.pack_into("<H", value, 68, {"x86": 0x14c, "x64": 0x8664, "arm64": 0xaa64}[cpu])
        elif spec["system"] == "darwin":
            value = bytearray(64)
            value[:4] = b"\xcf\xfa\xed\xfe"
            struct.pack_into("<I", value, 4, {"x64": 0x01000007, "arm64": 0x0100000c}[cpu])
        else:
            value = bytearray(64)
            value[:6] = b"\x7fELF\x02\x01"
            struct.pack_into("<H", value, 18, {"x64": 62, "arm64": 183}[cpu])
        return bytes(value)

    def layout(self, target):
        root = self.root / target
        for item in ("include", "libcef_dll", "cmake", "Release", "Resources"):
            (root / item).mkdir(parents=True)
        (root / "include/cef_version.h").write_text('#define CEF_VERSION "%s"\n' % self.lock["cef"]["version"])
        for item in ("include/cef_api_hash.h", "cmake/FindCEF.cmake", "Resources/icudtl.dat"):
            (root / item).write_text("fixture")
        binary = distribution.binary_path(root, target)
        binary.parent.mkdir(parents=True, exist_ok=True)
        binary.write_bytes(self.binary(target))
        if target.startswith("windows"):
            for item in ("libcef.dll", "bootstrap.exe", "chrome_elf.dll"):
                (root / "Release" / item).write_bytes(self.binary(target))
            (root / "Release/libcef.lib").write_text("fixture")
        elif target.startswith("macos"):
            framework = root / "Release/Chromium Embedded Framework.framework"
            (framework / "Resources").mkdir()
            (framework / "Resources/Info.plist").write_text("fixture")
            (framework / "Libraries").mkdir()
            (framework / "Libraries/libcef_sandbox.dylib").write_bytes(self.binary(target))
        return root

    def options(self, target):
        return argparse.Namespace(lock=distribution.DEFAULT_LOCK, target=target, build_root=self.root,
                                  jobs=None, timeout=10, offline=True, gen_only=False, regen=False,
                                  distribution=None, dest=None, replace=False)

    def test_target_detection(self):
        cases = [("Darwin", "arm64", 64, "macosarm64"), ("Darwin", "x86_64", 64, "macosx64"),
                 ("Windows", "AMD64", 64, "windows64"), ("Windows", "AMD64", 32, "windows32"),
                 ("Windows", "ARM64", 64, "windowsarm64"), ("Linux", "x86_64", 64, "linux64"),
                 ("Linux", "aarch64", 64, "linuxarm64")]
        for system, machine, bits, expected in cases:
            with self.subTest(expected=expected):
                self.assertEqual(fetch.detect_platform(system, machine, bits), expected)
        for system, machine in (("Darwin", "i386"), ("Linux", "riscv64"), ("Linux", "i686")):
            with self.subTest(system=system, machine=machine), self.assertRaises(ValueError):
                fetch.detect_platform(system, machine, 64)

    def test_seven_binary_layouts(self):
        self.assertEqual(len(self.lock["targets"]), 7)
        for target, spec in self.lock["targets"].items():
            with self.subTest(target=target):
                result = distribution.validate_layout(self.layout(target), target, self.lock)
                self.assertEqual(result["architectures"], [spec["target_cpu"]])

    def test_lock_cannot_omit_target_or_mislabel_cpu(self):
        path = self.root / "lock.json"
        for mutation in (lambda data: data["targets"].pop("windows32"),
                         lambda data: data["targets"]["windowsarm64"].update(target_cpu="x64")):
            data = json.loads(json.dumps(self.lock))
            mutation(data)
            path.write_text(json.dumps(data))
            with self.assertRaises(ValueError):
                distribution.read_lock(path)

    def test_wrong_binary_and_version_rejected(self):
        root = self.layout("windows64")
        (root / "Release/libcef.dll").write_bytes(self.binary("windows32"))
        with self.assertRaisesRegex(ValueError, r"(?i)arch"):
            distribution.validate_layout(root, "windows64", self.lock)
        (root / "Release/libcef.dll").write_bytes(self.binary("windows64"))
        (root / "include/cef_version.h").write_text('#define CEF_VERSION "0.0"')
        with self.assertRaisesRegex(ValueError, r"(?i)version"):
            distribution.validate_layout(root, "windows64", self.lock)

    def test_missing_sandbox_rejected(self):
        root = self.layout("windows64")
        (root / "Release/bootstrap.exe").unlink()
        with self.assertRaisesRegex(ValueError, "bootstrap.exe"):
            distribution.validate_layout(root, "windows64", self.lock)

    def test_manifest_tampering_rejected(self):
        root = self.layout("linux64")
        distribution.write_manifest(root, "linux64", self.lock, "official", archive_sha1=self.lock["targets"]["linux64"]["official_sha1"])
        self.assertEqual(distribution.inspect(root, "linux64", self.lock, True)["integrity"], "verified")
        (root / "Resources/icudtl.dat").write_text("changed")
        with self.assertRaisesRegex(ValueError, r"(?i)(integrity|manifest|sha-256)"):
            distribution.inspect(root, "linux64", self.lock, True)

    def test_legacy_install_not_silently_verified(self):
        root = self.layout("linuxarm64")
        self.assertEqual(distribution.inspect(root, "linuxarm64", self.lock)["integrity"], "unverified")
        with self.assertRaisesRegex(ValueError, r"(?i)(--replace|(?:no|missing|lacks|without)\b.*manifest)"):
            distribution.inspect(root, "linuxarm64", self.lock, True)

    def test_manifest_source_and_commit_rejected(self):
        root = self.layout("linux64")
        distribution.write_manifest(root, "linux64", self.lock, "unknown")
        with self.assertRaisesRegex(ValueError, r"(?i)source"):
            distribution.inspect(root, "linux64", self.lock, True)
        distribution.write_manifest(root, "linux64", self.lock, "patched", patches=self.lock["patches"],
                                    cef_commit="wrong")
        with self.assertRaisesRegex(ValueError, r"(?i)commit"):
            distribution.inspect(root, "linux64", self.lock, True)

    def test_disk_guard_preserves_destination(self):
        (self.root / "keep").write_text("old")
        with mock.patch("shutil.disk_usage", return_value=mock.Mock(free=1024)), self.assertRaisesRegex(ValueError, r"(?i)(disk|space)"):
            distribution.require_space(self.root, 2048)
        self.assertEqual((self.root / "keep").read_text(), "old")
        context = build.Build(self.options("macosarm64"))
        with mock.patch.object(build.shutil, "disk_usage", return_value=mock.Mock(free=39 * build.GIB)), self.assertRaisesRegex(RuntimeError, r"(?i)(disk|40 GiB)"):
            context.disk_guard()

    def test_timeout_cleans_own_process_tree(self):
        marker = self.root / "child-survived"
        child = "import signal,time,pathlib;signal.signal(signal.SIGTERM,signal.SIG_IGN);time.sleep(1);pathlib.Path(%r).write_text('survived');time.sleep(60)" % str(marker)
        parent = "import subprocess,sys,time;subprocess.Popen([sys.executable,'-c',%r]);time.sleep(60)" % child
        with self.assertRaises(subprocess.TimeoutExpired):
            build.run([sys.executable, "-c", parent], timeout=0.3)
        time.sleep(1.1)
        self.assertFalse(marker.exists(), "Child process spawned by this test survived after command timeout")

    def test_tar_paths_links_and_special_files_rejected(self):
        cases = [("../escape", None, None), ("/escape", None, None), ("pkg/a", "../../escape", tarfile.SYMTYPE),
                 ("pkg/a", "elsewhere", tarfile.LNKTYPE), ("pkg/device", None, tarfile.CHRTYPE)]
        for name, link, kind in cases:
            with self.subTest(name=name, link=link):
                archive = self.root / "bad.tar.bz2"
                with tarfile.open(archive, "w:bz2") as out:
                    entry = tarfile.TarInfo(name)
                    if kind:
                        entry.type = kind
                    if link:
                        entry.linkname = link
                    out.addfile(entry)
                with self.assertRaises(ValueError):
                    fetch.extract_safe(archive, self.root / "staging", "pkg")

    def test_tar_valid_internal_link(self):
        archive = self.root / "valid.tar.bz2"
        with tarfile.open(archive, "w:bz2") as out:
            entry = tarfile.TarInfo("pkg/files/data")
            entry.size = 3
            out.addfile(entry, io.BytesIO(b"ok!"))
            link = tarfile.TarInfo("pkg/link")
            link.type = tarfile.SYMTYPE
            link.linkname = "files/data"
            out.addfile(link)
        fetch.extract_safe(archive, self.root / "staging", "pkg")
        self.assertEqual((self.root / "staging/pkg/link").read_bytes(), b"ok!")

    def test_activate_preserves_previous_and_rollback_on_failure(self):
        destination = self.root / "installed"
        destination.mkdir()
        (destination / "old").write_text("keep")
        with self.assertRaises(ValueError):
            distribution.activate(self.root / "missing", destination)
        with self.assertRaises(OSError):
            distribution.activate(self.root / "missing", destination, True)
        self.assertEqual((destination / "old").read_text(), "keep")
        self.assertEqual(list(self.root.glob("*.backup-*")), [])
        staged = self.root / "stage"
        staged.mkdir()
        (staged / "new").write_text("new")
        backup = pathlib.Path(distribution.activate(staged, destination, True))
        self.assertEqual((backup / "old").read_text(), "keep")
        self.assertEqual((destination / "new").read_text(), "new")

    def test_build_target_config_and_job_limit(self):
        for target, spec in self.lock["targets"].items():
            with self.subTest(target=target):
                context = build.Build(self.options(target))
                self.assertEqual(context.jobs, 2)
                self.assertEqual(context.env["GN_OUT_CONFIGS"], "Release_GN_" + spec["target_cpu"])
                self.assertEqual(context.flags, [] if target == "windows32" else ["--arm64-build" if spec["target_cpu"] == "arm64" else "--x64-build"])
                self.assertEqual(context.env["DEPOT_TOOLS_UPDATE"], "0")
                main = "cefsimple" if spec["system"] == "linux" else self.lock["build"]["ninja_target"]
                extra = {"windows": ["bootstrap", "bootstrapc"], "linux": ["chrome_sandbox"]}.get(spec["system"], [])
                self.assertEqual(context.ninja_targets(), [main] + extra)
        options = self.options("macosarm64")
        options.jobs = 8
        with self.assertRaisesRegex(ValueError, r"(?i)(VLX_CEF_MAX_JOBS|jobs|parallel|concurren)"):
            build.Build(options)

    def test_gn_wrong_cpu_rejected(self):
        context = build.Build(self.options("macosx64"))
        context.output.mkdir(parents=True)
        (context.output / "args.gn").write_text('is_debug=false\ntarget_cpu="arm64"\nis_official_build=true\nsymbol_level=1\n')
        with self.assertRaisesRegex(RuntimeError, "target_cpu"):
            context.verify_config()
        (context.output / "args.gn").write_text('is_debug=false\ntarget_cpu="x64"\nis_official_build=true\nsymbol_level=1\n')
        context.verify_config()

    def test_resource_guard_rejects_low_memory_and_busy_host(self):
        context = build.Build(self.options("macosarm64"))
        with mock.patch.object(build.shutil, "disk_usage", return_value=mock.Mock(free=200 * build.GIB)), mock.patch.object(build, "physical_memory", return_value=8 * build.GIB):
            with self.assertRaisesRegex(RuntimeError, r"(?i)(memory|ram|16 GiB)"):
                context.resources()
        with mock.patch.object(build.shutil, "disk_usage", return_value=mock.Mock(free=200 * build.GIB)), mock.patch.object(build, "physical_memory", return_value=24 * build.GIB), mock.patch.object(build.os, "getloadavg", return_value=(1000, 1, 1), create=True):
            with self.assertRaisesRegex(RuntimeError, r"(?i)load"):
                context.resources(compile_work=True)


if __name__ == "__main__":
    unittest.main()
