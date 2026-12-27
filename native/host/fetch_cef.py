#!/usr/bin/env python3
"""Fetch and verify official standard CEF binary distributions for all seven targets pinned in cef-build/cef-lock.json.

Official distributions do not include custom VlxWebView patches. --describe prints metadata without downloading;
--verify-only validates an existing installation; --replace switches to the official package while backing up the
previous directory. Legacy installations missing an integrity manifest are never silently accepted.
"""

import argparse
import json
import pathlib
import platform
import shutil
import struct
import sys
import tarfile
import tempfile
import urllib.parse
import urllib.request

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent / "cef-build"))
from distribution import DEFAULT_LOCK, activate, digest_file, inspect, read_lock, require_space, validate_layout, write_manifest

HERE = pathlib.Path(__file__).resolve().parent


def detect_platform(system=None, machine=None, bits=None):
    system = (system or platform.system()).lower()
    machine = (machine or platform.machine()).lower()
    bits = bits or (64 if sys.maxsize > 2**32 else 32)
    if machine in ("arm64", "aarch64"):
        arch = "arm64"
    elif machine in ("x86_64", "amd64", "x64"):
        arch = "x64"
    elif machine in ("x86", "i386", "i686"):
        arch = "x86"
    else:
        raise ValueError("Cannot auto-select CEF target: unknown CPU architecture " + machine)
    # 32-bit Windows Python can run on 64-bit Windows; select x86 when the client process is 32-bit.
    if system == "windows" and bits == 32:
        arch = "x86"
    mapping = {("darwin", "arm64"): "macosarm64", ("darwin", "x64"): "macosx64",
               ("windows", "arm64"): "windowsarm64", ("windows", "x64"): "windows64",
               ("windows", "x86"): "windows32", ("linux", "arm64"): "linuxarm64",
               ("linux", "x64"): "linux64"}
    if (system, arch) not in mapping:
        raise ValueError("Automatic target selection is not supported for %s/%s; please specify a supported target" % (system, arch))
    return mapping[system, arch]


def extract_safe(archive, destination, name):
    """Allow only the expected top-level directory and internal links; reject path traversal, devices, and special files."""
    destination = pathlib.Path(destination).resolve()
    with tarfile.open(archive, "r:bz2") as source:
        members = source.getmembers()
        for entry in members:
            pure = pathlib.PurePosixPath(entry.name)
            if "\\" in entry.name or pure.is_absolute() or ".." in pure.parts or any(":" in part for part in pure.parts) or not pure.parts or pure.parts[0] != name:
                raise ValueError("Archive contains out-of-bounds path")
            if not (entry.isfile() or entry.isdir() or entry.issym() or entry.islnk()):
                raise ValueError("Archive contains special file")
            if entry.issym() or entry.islnk():
                link = pathlib.PurePosixPath(entry.linkname)
                if link.is_absolute() or "\\" in entry.linkname:
                    raise ValueError("Archive contains out-of-bounds link")
                base = destination if entry.islnk() else destination / pure.parent
                resolved = (base / str(link)).resolve()
                try:
                    resolved.relative_to(destination / name)
                except ValueError as exc:
                    raise ValueError("Archive contains out-of-bounds link") from exc
        # Validate every member before extracting; staging is a fresh directory and never reuses untrusted files.
        require_space(destination, sum(entry.size for entry in members if entry.isfile()))
        for entry in members:
            resolved = (destination / entry.name).resolve()
            try:
                resolved.relative_to(destination / name)
            except ValueError as exc:
                raise ValueError("Archive link chain escapes target directory") from exc
            options = {"filter": "data"} if hasattr(tarfile, "data_filter") else {}
            source.extract(entry, destination, set_attrs=True, **options)


def download(url, destination):
    partial = destination.with_suffix(destination.suffix + ".part")
    with urllib.request.urlopen(url, timeout=60) as response, partial.open("wb") as output:
        shutil.copyfileobj(response, output, 1 << 20)
    partial.replace(destination)


def main():
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, "reconfigure"):
            stream.reconfigure(encoding="utf-8", errors="replace")
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("target", nargs="?")
    parser.add_argument("--lock", type=pathlib.Path, default=DEFAULT_LOCK)
    parser.add_argument("--dest", type=pathlib.Path, default=HERE / "third_party")
    parser.add_argument("--cache", type=pathlib.Path, default=pathlib.Path.home() / "Temp/vlx-webview-cef")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--describe", action="store_true")
    mode.add_argument("--verify-only", action="store_true")
    parser.add_argument("--replace", action="store_true")
    options = parser.parse_args()
    try:
        lock = read_lock(options.lock)
        target = options.target or detect_platform()
        if target not in lock["targets"]:
            raise ValueError("Unknown target %s; valid targets: %s" % (target, ", ".join(lock["targets"])))
        name = "cef_binary_%s_%s" % (lock["cef"]["version"], target)
        archive = name + ".tar.bz2"
        url = "https://cef-builds.spotifycdn.com/" + urllib.parse.quote(archive)
        metadata = {"target": target, "version": lock["cef"]["version"], "archive": archive,
                    "url": url, "sha1": lock["targets"][target]["official_sha1"],
                    "size": lock["targets"][target]["official_size"], "business_patches": False}
        if options.describe:
            print(json.dumps(metadata, ensure_ascii=False, indent=2))
            return
        destination = options.dest.resolve() / name
        if options.verify_only:
            print(json.dumps(inspect(destination, target, lock, require_manifest=True), indent=2))
            return
        if destination.exists() and not options.replace:
            print(json.dumps(inspect(destination, target, lock, require_manifest=True), ensure_ascii=False, indent=2))
            return
        options.dest.mkdir(parents=True, exist_ok=True)
        options.cache.mkdir(parents=True, exist_ok=True)
        cached = options.cache.resolve() / archive
        if not (cached.is_file() and digest_file(cached, "sha1") == metadata["sha1"]):
            require_space(options.cache, metadata["size"])
            print("Downloading " + archive, flush=True)
            download(url, cached)
        actual = digest_file(cached, "sha1")
        if actual != metadata["sha1"] or cached.stat().st_size != metadata["size"]:
            raise ValueError("Official archive verification failed: SHA-1=%s, size=%d; keeping failed archive for inspection without installing" % (actual, cached.stat().st_size))
        with tempfile.TemporaryDirectory(prefix=".cef-install-", dir=options.dest) as staging:
            extract_safe(cached, staging, name)
            staged = pathlib.Path(staging) / name
            validate_layout(staged, target, lock)
            write_manifest(staged, target, lock, "official", archive_sha1=actual, archive_sha256=digest_file(cached))
            backup = activate(staged, destination, options.replace)
        print(json.dumps({"installed": str(destination), "backup": backup, "target": target,
                          "archive_sha256": digest_file(cached), "business_patches": False}, ensure_ascii=False, indent=2))
    except (OSError, ValueError, KeyError, struct.error, tarfile.TarError) as exc:
        parser.exit(1, "Failed to fetch CEF: %s\n" % exc)


if __name__ == "__main__":
    main()
