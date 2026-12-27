"""Validate CEF distribution structure, version, binary architecture, and installation integrity (Python standard library only)."""

import argparse
import hashlib
import json
import os
import pathlib
import re
import struct
import uuid

HERE = pathlib.Path(__file__).resolve().parent
DEFAULT_LOCK = HERE / "cef-lock.json"
MANIFEST = "VLX_DISTRIBUTION.json"


def require_space(path, size):
    import shutil
    ancestor = pathlib.Path(path).resolve()
    while not ancestor.exists():
        ancestor = ancestor.parent
    # Reserve 1 GiB so installing never exhausts disk space needed by other tasks.
    required = size + 1024**3
    if shutil.disk_usage(ancestor).free < required:
        raise ValueError("Insufficient disk space: at least %d bytes required (including 1 GiB reserve)" % required)


def digest_file(path, algorithm="sha256"):
    digest = hashlib.new(algorithm)
    with open(path, "rb") as source:
        for chunk in iter(lambda: source.read(1 << 20), b""):
            digest.update(chunk)
    return digest.hexdigest()


def read_lock(path=DEFAULT_LOCK):
    with open(path, encoding="utf-8") as source:
        lock = json.load(source)
    if not re.fullmatch(r"\d+\.\d+\.\d+\+g[0-9a-f]+\+chromium-\d+\.\d+\.\d+\.\d+", lock["cef"]["version"]):
        raise ValueError("Invalid CEF version format in lock file")
    expected_targets = {"windows32", "windows64", "windowsarm64", "macosx64", "macosarm64", "linux64", "linuxarm64"}
    if set(lock["targets"]) != expected_targets:
        raise ValueError("Lock file must explicitly define all seven targets without omissions or unknown entries")
    for name, target in lock["targets"].items():
        if not re.fullmatch(r"(windows(32|64|arm64)|macos(x64|arm64)|linux(64|arm64))", name):
            raise ValueError("Lock file contains unknown target: " + name)
        if not re.fullmatch(r"[0-9a-f]{40}", target["official_sha1"]):
            raise ValueError("Invalid official package SHA-1 format: " + name)
        cpu = "arm64" if name.endswith("arm64") else "x86" if name == "windows32" else "x64"
        system = "windows" if name.startswith("windows") else "darwin" if name.startswith("macos") else "linux"
        fields = {"target_cpu": cpu, "system": system, "project_arch": "x86_64" if cpu == "x64" else cpu,
                  "target_os": {"windows": "win", "darwin": "mac", "linux": "linux"}[system], "config_dir": "Release_GN_" + cpu}
        if any(target.get(key) != value for key, value in fields.items()):
            raise ValueError("Inconsistent target system, CPU, or output configuration: " + name)
        if type(target.get("official_size")) is not int or target["official_size"] <= 0:
            raise ValueError("Invalid official package size: " + name)
    return lock


def binary_path(root, target):
    if target.startswith("macos"):
        return root / "Release/Chromium Embedded Framework.framework/Chromium Embedded Framework"
    return root / ("Release/libcef.dll" if target.startswith("windows") else "Release/libcef.so")


def binary_architectures(path):
    """Read PE, ELF, or Mach-O file headers without executing target-platform binaries."""
    with open(path, "rb") as source:
        header = source.read(64)
        if header[:2] == b"MZ":
            source.seek(struct.unpack_from("<I", header, 60)[0])
            pe = source.read(6)
            if pe[:4] != b"PE\0\0":
                raise ValueError("Invalid PE signature: " + str(path))
            machine = struct.unpack_from("<H", pe, 4)[0]
            architectures = {0x14C: "x86", 0x8664: "x64", 0xAA64: "arm64"}
        elif header[:4] == b"\x7fELF":
            endian = {1: "<", 2: ">"}.get(header[5])
            if not endian:
                raise ValueError("Invalid ELF endianness")
            machine = struct.unpack_from(endian + "H", header, 18)[0]
            architectures = {3: "x86", 62: "x64", 183: "arm64"}
        elif header[:4] in (b"\xcf\xfa\xed\xfe", b"\xfe\xed\xfa\xcf"):
            endian = "<" if header[:4] == b"\xcf\xfa\xed\xfe" else ">"
            machine = struct.unpack_from(endian + "I", header, 4)[0]
            architectures = {0x01000007: "x64", 0x0100000C: "arm64"}
        else:
            raise ValueError("Unsupported binary header (single-architecture PE, ELF, or Mach-O required): " + str(path))
        if machine not in architectures:
            raise ValueError("Unknown binary architecture: 0x%x" % machine)
        return [architectures[machine]]


def validate_layout(root, target, lock):
    root = pathlib.Path(root).resolve()
    for item in ("include/cef_version.h", "include/cef_api_hash.h", "libcef_dll", "cmake/FindCEF.cmake", "Release"):
        if not (root / item).exists():
            raise ValueError("CEF distribution is missing " + item)
    text = (root / "include/cef_version.h").read_text(encoding="utf-8")
    version = re.search(r'^#define CEF_VERSION "([^"]+)"', text, re.M)
    if not version or version[1] != lock["cef"]["version"]:
        raise ValueError("CEF header version mismatch with lock file")
    binary = binary_path(root, target)
    actual = binary_architectures(binary)
    expected = lock["targets"][target]["target_cpu"]
    if expected not in actual:
        raise ValueError("CEF binary architecture mismatch: expected %s, got %s" % (expected, actual))
    if target.startswith("windows"):
        for name in ("libcef.lib", "bootstrap.exe", "chrome_elf.dll"):
            entry = root / "Release" / name
            if not entry.is_file():
                raise ValueError("Windows distribution is missing " + name)
            if name != "libcef.lib" and binary_architectures(entry) != actual:
                raise ValueError("Windows sandbox bootstrap architecture mismatch: " + name)
    if target.startswith("macos"):
        if not (root / "Release/Chromium Embedded Framework.framework/Resources/Info.plist").exists():
            raise ValueError("macOS framework is missing Resources/Info.plist")
        sandbox = root / "Release/Chromium Embedded Framework.framework/Libraries/libcef_sandbox.dylib"
        if not sandbox.is_file():
            raise ValueError("macOS distribution is missing libcef_sandbox.dylib")
        if binary_architectures(sandbox) != actual:
            raise ValueError("macOS sandbox library architecture mismatch")
    elif not (root / "Resources/icudtl.dat").is_file():
        raise ValueError("CEF distribution is missing Resources/icudtl.dat")
    return {"target": target, "version": version[1], "architectures": actual,
            "binary": str(binary), "binary_sha256": digest_file(binary)}


def tree_entries(root):
    result = {}
    root = pathlib.Path(root).resolve()
    for item in sorted(root.rglob("*")):
        relative = item.relative_to(root).as_posix()
        if relative == MANIFEST:
            continue
        if item.is_symlink():
            resolved = item.resolve()
            try:
                resolved.relative_to(root)
            except ValueError as exc:
                raise ValueError("Distribution symlink points outside root: " + relative) from exc
            result[relative] = {"link": os.readlink(item)}
        elif item.is_file():
            result[relative] = {"sha256": digest_file(item), "size": item.stat().st_size}
    return result


def write_manifest(root, target, lock, source, **details):
    metadata = {"schema": 1, "target": target, "version": lock["cef"]["version"],
                "source": source, "files": tree_entries(root), **details}
    (pathlib.Path(root) / MANIFEST).write_text(json.dumps(metadata, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    return metadata


def inspect(root, target, lock, require_manifest=False):
    info = validate_layout(root, target, lock)
    marker = pathlib.Path(root) / MANIFEST
    if marker.exists():
        metadata = json.loads(marker.read_text(encoding="utf-8"))
        if metadata.get("schema") != 1 or metadata.get("target") != target or metadata.get("version") != lock["cef"]["version"]:
            raise ValueError("Distribution integrity manifest does not match target or version")
        if metadata.get("source") not in ("official", "patched"):
            raise ValueError("Distribution manifest has an invalid source")
        if metadata.get("source") == "official" and metadata.get("archive_sha1") != lock["targets"][target]["official_sha1"]:
            raise ValueError("Distribution source SHA-1 does not match lock file")
        if metadata.get("source") == "patched" and metadata.get("patches") != lock["patches"]:
            raise ValueError("Patched distribution patch list does not match lock file")
        if metadata.get("source") == "patched":
            for component in ("cef", "chromium", "depot_tools"):
                if metadata.get(component + "_commit") != lock[component]["commit"]:
                    raise ValueError("Patched distribution source commit does not match lock file: " + component)
            if not re.fullmatch(r"[0-9a-f]{64}", metadata.get("gn_args_sha256", "")):
                raise ValueError("Patched distribution is missing GN args SHA-256")
        if tree_entries(root) != metadata.get("files"):
            raise ValueError("CEF distribution files do not match SHA-256 integrity manifest; restore a verified distribution")
        info.update(source=metadata["source"], integrity="verified", manifest_sha256=digest_file(marker))
    elif require_manifest:
        raise ValueError("CEF distribution has no integrity manifest (missing integrity manifest); cannot skip verification, reinstall from a verified archive with --replace")
    else:
        info.update(source="legacy-patched" if (pathlib.Path(root) / "VLX_BUILD_INFO.txt").exists() else "legacy-unknown",
                    integrity="unverified")
    return info


def activate(staged, destination, replace=False):
    """Switch a distribution directory on the same volume, keeping a backup and rolling back on failure without deleting other versions or platforms."""
    destination = pathlib.Path(destination)
    if destination.exists() and not replace:
        raise ValueError("Destination directory already exists; pass --replace explicitly to switch: " + str(destination))
    backup = None
    if destination.exists():
        backup = destination.with_name(destination.name + ".backup-" + uuid.uuid4().hex)
        destination.rename(backup)
    try:
        pathlib.Path(staged).rename(destination)
    except BaseException:
        if backup:
            backup.rename(destination)
        raise
    return str(backup) if backup else None


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=pathlib.Path, required=True)
    parser.add_argument("--target", required=True)
    parser.add_argument("--lock", type=pathlib.Path, default=DEFAULT_LOCK)
    parser.add_argument("--require-manifest", action="store_true")
    options = parser.parse_args()
    try:
        print(json.dumps(inspect(options.root, options.target, read_lock(options.lock), options.require_manifest), ensure_ascii=False, indent=2))
    except (OSError, ValueError, KeyError, struct.error) as exc:
        parser.exit(1, "CEF validation failed: %s\n" % exc)


if __name__ == "__main__":
    main()
