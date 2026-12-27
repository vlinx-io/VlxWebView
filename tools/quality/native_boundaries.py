#!/usr/bin/env python3
"""Directly exercises production dimension conversion and shared-memory recreation with POSIX small-file guards and no CEF."""
import argparse
import json
import logging
import os
import platform
import re
import shutil
import sys
from pathlib import Path

sys.dont_write_bytecode = True
from run import ROOT, Evidence, digest, require_lease, save, snapshot, utc

SOURCES = ("native/host/src/protocol.h", "native/host/src/protocol.cc",
           "native/host/src/frame_writer.h", "native/host/src/frame_writer.cc", "native/host/src/platform.h",
           "tools/quality/native_boundaries.cc")


def native_child_environment():
    required = ("HOME", "PATH", "LANG", "TMPDIR")
    missing = [key for key in required if not os.environ.get(key)]
    if missing:
        raise ValueError("required native environment names are missing: " + ", ".join(missing))
    environment = {key: os.environ[key] for key in required}
    if "JAVA_HOME" in os.environ:
        environment["JAVA_HOME"] = os.environ["JAVA_HOME"]
    environment["PYTHONDONTWRITEBYTECODE"] = "1"
    return environment


def main():
    logging.basicConfig(level=logging.INFO, format="%(asctime)s [%(levelname)-5s] [system] %(message)s", datefmt="%Y-%m-%d %H:%M:%S")
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", required=True)
    parser.add_argument("--lease-file")
    parser.add_argument("--mode", choices=("prepare", "compile", "execute"), default="execute")
    parser.add_argument("--prepared-source", action="store_true")
    args = parser.parse_args()
    if args.prepared_source:
        out = Path(args.output).resolve()
        if (ROOT / "target").resolve() not in out.parents or (out / "commands.json").exists() or (out / "result.json").exists():
            raise ValueError("prepared output must be isolated and not previously compiled or executed")
        manifest = json.loads((out / "source-manifest.json").read_text())
        marker = json.loads((out / "copy-only.json").read_text())
        if marker.get("state") != "SOURCE_ONLY_NOT_COMPILED_NOT_EXECUTED":
            raise ValueError("prepared native source is not ready")
        if manifest["snapshot"] != {name: digest(out / "build/source" / name) for name in SOURCES}:
            raise ValueError("prepared native source changed")
        evidence = Evidence.__new__(Evidence)
        evidence.output, evidence.commands = out, []
        save(out / "environment-execute.json", snapshot())
    else:
        evidence = Evidence(args.output)
        original = {name: digest(ROOT / name) for name in SOURCES}
        for name in SOURCES:
            destination = evidence.output / "build/source" / name
            destination.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(ROOT / name, destination)
        copied = {name: digest(evidence.output / "build/source" / name) for name in SOURCES}
        after = {name: digest(ROOT / name) for name in SOURCES}
        manifest = {"original": original, "snapshot": copied, "afterCopy": after}
        save(evidence.output / "source-manifest.json", manifest)
        if original != copied or copied != after:
            raise ValueError("native production source changed during copying")
    if args.mode == "prepare":
        save(evidence.output / "copy-only.json", {"utc": utc(), "state": "SOURCE_ONLY_NOT_COMPILED_NOT_EXECUTED", "sourceCount": len(SOURCES)})
        return 0
    if platform.system() not in ("Darwin", "Linux"):
        save(evidence.output / "result.json", {"status": "UNVERIFIED", "counts": None, "reason": "POSIX resource guards only; Windows requires a separate approved adapter"})
        return 2
    if args.mode == "execute":
        if not args.lease_file:
            raise ValueError("execution requires a granted global-acceptance lease")
        require_lease(args.lease_file, "global-acceptance")
    source = evidence.output / "build/source"
    native = source / "native/host/src"
    binary = evidence.output / "build/native-boundaries"
    environment = native_child_environment()
    version = evidence.command("compiler-version", ["c++", "--version"], timeout=10, env=environment)
    compile_record = None
    if version["exitCode"] == 0:
        compile_record = evidence.command("native-boundaries-compile", ["c++", "-std=c++17", "-O1", "-pthread", "-I", str(native),
            str(source / "tools/quality/native_boundaries.cc"), str(native / "protocol.cc"), str(native / "frame_writer.cc"), "-o", str(binary)], timeout=90, env=environment)
    runtime, counts = None, None
    if compile_record and compile_record["exitCode"] == 0 and args.mode == "execute":
        runtime = evidence.command("native-boundaries", [str(binary)], timeout=30, cwd=evidence.output, env=environment)
        matches = re.findall(r"event=summary passed=(\d+) failed=(\d+) unverified=(\d+)", Path(runtime["log"]).read_text())
        counts = [int(value) for value in matches[-1]] if matches else None
    changed = [name for name in SOURCES if digest(source / name) != manifest["snapshot"][name]]
    failed = bool(changed) or version["exitCode"] not in (0,2) or bool(compile_record and compile_record["exitCode"] not in (0,2)) or bool(runtime and runtime["exitCode"] not in (0,2))
    status = "FAIL" if failed else "PASS_COMPILE_ONLY" if args.mode == "compile" and compile_record and compile_record["exitCode"] == 0 else "PASS_NATIVE_BOUNDARIES" if runtime and runtime["exitCode"] == 0 and counts == [5,0,0] else "UNVERIFIED"
    save(evidence.output / "result.json", {"status": status, "counts": counts, "mode": args.mode, "compilerVersion": version,
        "compileCommand": compile_record, "runtimeCommand": runtime, "runtimeTestsExecuted": sum(counts) if counts else 0,
        "childEnvironmentKeys": sorted(environment),
        "snapshotChangesDuringRun": changed, "workingTreeChangesDuringRun": [name for name in SOURCES if digest(ROOT / name) != manifest["original"][name]],
        "runnerSha256": digest(__file__), "artifactSha256": digest(binary) if binary.is_file() else None,
        "boundary": "production PhysicalPixels and FrameWriter::Recreate, POSIX; no full CEF business dispatch, valid giant mapping, Windows handle or real UI proof"})
    return 1 if status == "FAIL" else 0 if status.startswith("PASS") else 2


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (ValueError, OSError, KeyError) as error:
        logging.getLogger("vlxwebview.quality").error("event=nativeBoundaries status=UNVERIFIED reason=%s", error, exc_info=True)
        sys.exit(2)
