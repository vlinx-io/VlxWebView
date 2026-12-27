#!/usr/bin/env python3
"""Package a built native host into a platform binary JAR (similar in layout to jxbrowser-mac-arm / -win64 / -linux64).

Usage: python3 native/host/package_native.py --version 0.1.0 --out <output-dir> [--build-dir native/host/build]

Produces <output-dir>/vlx-webview-<suffix>-<version>.jar and .pom. Inside the JAR:

    io/vlinx/webview/native/<platform>/host.tar.gz      Native host bundle and third-party licenses
    io/vlinx/webview/native/<platform>/host.properties  Version, platform, CEF version, and archive SHA-256

Extracted at runtime by io.vlinx.webview.ChromiumBinaries. Only accepts hosts built against patched CEF
(VLX_REQUIRE_PATCHED_CEF=ON in the CMake build directory).
Archive creation is deterministic: identical inputs produce byte-identical outputs across runs.
Cross-platform using only the Python standard library.
"""

import argparse
import gzip
import hashlib
import io
import os
import platform
import stat
import sys
import tarfile
import zipfile
from pathlib import Path

HERE = Path(__file__).resolve().parent

# Platform identifier (matching ChromiumBinaries.platform()) -> (artifact suffix, CEF distribution suffix)
PLATFORMS = {
    "mac-arm64": ("mac-arm", "macosarm64"),
    "windows-x64": ("win64", "windows64"),
    "linux-x64": ("linux64", "linux64"),
}

# Runtime file manifest from CEF 151 cmake/cef_variables.cmake; optional files are included when present.
RUNTIME = {
    "windows-x64": {
        "required": ["vlxhost.exe", "vlxhost.dll", "chrome_elf.dll", "libcef.dll", "libEGL.dll", "libGLESv2.dll",
                     "v8_context_snapshot.bin", "vk_swiftshader.dll", "vk_swiftshader_icd.json", "vulkan-1.dll",
                     "d3dcompiler_47.dll", "chrome_100_percent.pak", "chrome_200_percent.pak", "resources.pak",
                     "icudtl.dat", "locales", "engine-version.properties"],
        "optional": ["dxil.dll", "dxcompiler.dll"],
    },
    "linux-x64": {
        "required": ["vlxhost", "libcef.so", "libEGL.so", "libGLESv2.so", "libvk_swiftshader.so", "libvulkan.so.1",
                     "v8_context_snapshot.bin", "vk_swiftshader_icd.json", "chrome_100_percent.pak",
                     "chrome_200_percent.pak", "resources.pak", "icudtl.dat", "locales", "engine-version.properties"],
        "optional": ["chrome-sandbox", "libminigbm.so"],
    },
}

FIXED_MTIME = 1735689600  # 2025-01-01 00:00:00 UTC, fixed timestamp for reproducible archives
ZIP_TIME = (2025, 1, 1, 0, 0, 0)


def fail(message):
    print(f"Packaging failed: {message}", file=sys.stderr)
    sys.exit(1)


def detect_platform():
    system = platform.system()
    machine = platform.machine().lower()
    cpu = "arm64" if machine in ("arm64", "aarch64") else "x64"
    name = {"Darwin": "mac", "Windows": "windows", "Linux": "linux"}.get(system)
    key = f"{name}-{cpu}"
    if key not in PLATFORMS:
        fail(f"Unsupported platform: {system} {machine}")
    return key


def read_properties(path):
    props = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        if "=" in line and not line.startswith("#"):
            k, v = line.split("=", 1)
            props[k.strip()] = v.strip()
    return props


def collect(plat, release):
    """Return [(archive_path, local_path)], including directories and symlinks, sorted by archive_path."""
    entries = []
    if plat.startswith("mac-"):
        app = release / "vlxhost.app"
        if not (app / "Contents/MacOS/vlxhost").is_file():
            fail(f"Host binary not found: {app}")
        helpers = sorted((app / "Contents/Frameworks").glob("*Helper*.app"))
        if len(helpers) != 5:
            fail(f"Expected 5 helper app bundles, found {len(helpers)}")
        for root, dirs, files in os.walk(app):
            for name in dirs + files:
                path = Path(root) / name
                if path.is_symlink() and not path.exists():
                    fail(f"Broken symlink in host bundle: {path}; rebuild native/host")
                entries.append((path.relative_to(release).as_posix(), path))
            # Do not follow directory symlinks; package them as symlink entries.
            dirs[:] = [d for d in dirs if not (Path(root) / d).is_symlink()]
        entries.append(("vlxhost.app", app))
    else:
        spec = RUNTIME[plat]
        for name in spec["required"] + spec["optional"]:
            path = release / name
            if not path.exists():
                if name in spec["required"]:
                    fail(f"Missing required runtime file in build directory: {path}")
                continue
            entries.append((name, path))
            if path.is_dir():
                for child in sorted(path.rglob("*")):
                    entries.append((child.relative_to(release).as_posix(), child))
    return sorted(entries, key=lambda e: e[0])


def build_archive(entries, licenses):
    raw = io.BytesIO()
    with gzip.GzipFile(fileobj=raw, mode="wb", compresslevel=9, mtime=0) as gz:
        with tarfile.open(fileobj=gz, mode="w", format=tarfile.PAX_FORMAT) as tar:
            for arcname, path in entries + licenses:
                info = tarfile.TarInfo(arcname)
                info.mtime = FIXED_MTIME
                info.uid = info.gid = 0
                info.uname = info.gname = ""
                if path.is_symlink():
                    info.type = tarfile.SYMTYPE
                    info.linkname = os.readlink(path)
                    info.mode = 0o755
                    tar.addfile(info)
                elif path.is_dir():
                    info.type = tarfile.DIRTYPE
                    info.mode = 0o755
                    tar.addfile(info)
                else:
                    executable = bool(path.stat().st_mode & stat.S_IXUSR) or path.suffix.lower() in (".exe", ".dll")
                    if arcname in ("vlxhost", "chrome-sandbox"):
                        executable = True
                    info.mode = 0o755 if executable else 0o644
                    info.size = path.stat().st_size
                    with open(path, "rb") as f:
                        tar.addfile(info, f)
    return raw.getvalue()


def zip_entry(zf, name, data, compress):
    info = zipfile.ZipInfo(name, ZIP_TIME)
    info.compress_type = zipfile.ZIP_DEFLATED if compress else zipfile.ZIP_STORED
    info.external_attr = 0o644 << 16
    zf.writestr(info, data)


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--version", required=True)
    parser.add_argument("--out", required=True, type=Path)
    parser.add_argument("--build-dir", type=Path, default=HERE / "build")
    args = parser.parse_args()

    plat = detect_platform()
    suffix, cef_suffix = PLATFORMS[plat]
    build = args.build_dir.resolve()
    cache = build / "CMakeCache.txt"
    if not cache.is_file() or "VLX_REQUIRE_PATCHED_CEF:BOOL=ON" not in cache.read_text(encoding="utf-8", errors="replace"):
        fail(f"VLX_REQUIRE_PATCHED_CEF is not enabled in build directory: {build}")
    release = build / "Release"
    version_file = (release / "vlxhost.app/Contents/Resources/engine-version.properties"
                    if plat.startswith("mac-") else release / "engine-version.properties")
    if not version_file.is_file():
        fail(f"Missing {version_file}; build the native host first")
    engine = read_properties(version_file)
    cef_root = HERE / "third_party" / f"cef_binary_{engine['cef']}_{cef_suffix}"
    if not (cef_root / "VLX_DISTRIBUTION.json").is_file():
        fail(f"Patched CEF distribution used for build not found: {cef_root}")

    entries = collect(plat, release)
    licenses = [("licenses", cef_root), ("licenses/CEF-LICENSE.txt", cef_root / "LICENSE.txt"),
                ("licenses/Chromium-CREDITS.html", cef_root / "CREDITS.html")]
    # cef_root is passed for the "licenses" entry solely so build_archive treats it as a directory.
    archive = build_archive(entries, licenses)
    sha256 = hashlib.sha256(archive).hexdigest()
    host = {"mac-arm64": "vlxhost.app/Contents/MacOS/vlxhost", "windows-x64": "vlxhost.exe", "linux-x64": "vlxhost"}[plat]
    props = (f"version={args.version}\nplatform={plat}\ncef={engine['cef']}\nchromium={engine['chromium']}\n"
             f"host={host}\narchive.sha256={sha256}\narchive.bytes={len(archive)}\n")

    artifact = f"vlx-webview-{suffix}"
    args.out.mkdir(parents=True, exist_ok=True)
    jar = args.out / f"{artifact}-{args.version}.jar"
    base = f"io/vlinx/webview/native/{plat}/"
    manifest = (f"Manifest-Version: 1.0\nImplementation-Title: {artifact}\nImplementation-Version: {args.version}\n"
                f"Automatic-Module-Name: io.vlinx.webview.natives.{suffix.replace('-', '')}\n\n")
    with zipfile.ZipFile(jar, "w") as zf:
        zip_entry(zf, "META-INF/MANIFEST.MF", manifest, True)
        zip_entry(zf, base + "host.properties", props, True)
        zip_entry(zf, base + "host.tar.gz", archive, False)
    pom = f"""<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
  <modelVersion>4.0.0</modelVersion>
  <groupId>io.vlinx.webview</groupId>
  <artifactId>{artifact}</artifactId>
  <version>{args.version}</version>
  <packaging>jar</packaging>
  <name>VlxWebView {plat} binaries</name>
  <description>VlxWebView native host (CEF {engine['cef']}), extracted at runtime by io.vlinx.webview.ChromiumBinaries</description>
</project>
"""
    (args.out / f"{artifact}-{args.version}.pom").write_text(pom, encoding="utf-8")
    print(f"{jar} ({jar.stat().st_size / 1048576:.0f} MB), platform {plat}, {len(entries)} entries, archive sha256 {sha256}")


if __name__ == "__main__":
    main()
