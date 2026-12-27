#!/usr/bin/env python3
"""Shared-memory boundary harness against a fixed production snapshot; no CEF and no large file allocation."""
import argparse
import json
import logging
import platform
import re
import shutil
import sys
from pathlib import Path

sys.dont_write_bytecode = True
from run import ROOT, Evidence, digest, java_paths, require_lease, save, snapshot


def main():
    logging.basicConfig(level=logging.INFO, format="%(asctime)s [%(levelname)-5s] [system] %(message)s", datefmt="%Y-%m-%d %H:%M:%S")
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java-home", required=True)
    parser.add_argument("--output", required=True)
    parser.add_argument("--lease-file")
    parser.add_argument("--compile-only", action="store_true", help="compile only without executing boundary scenarios")
    parser.add_argument("--prepared-source", action="store_true", help="compile and run from an existing prepared copy-only snapshot without recopying the source tree")
    args = parser.parse_args()
    if args.prepared_source:
        out = Path(args.output).resolve()
        if (ROOT / "target").resolve() not in out.parents or (out / "result.json").exists() or (out / "commands.json").exists():
            raise ValueError("prepared output must be isolated and not previously executed")
        prepared = json.loads((out / "copy-only.json").read_text())
        manifest = json.loads((out / "source-manifest.json").read_text())
        if prepared["state"] != "SOURCE_ONLY_NOT_COMPILED_NOT_EXECUTED" or any(digest(out / "build/source" / name) != sha for name, sha in manifest["snapshot"].items()):
            raise ValueError("prepared source copy changed")
        evidence = Evidence.__new__(Evidence)
        evidence.output, evidence.commands = out, []
        save(out / "environment.json", snapshot())
    else:
        evidence = Evidence(args.output)
    if not args.compile_only:
        if not args.lease_file:
            raise ValueError("actual frame scenarios require --lease-file and a granted global-acceptance lease")
        require_lease(args.lease_file, "global-acceptance")
    java, javac = java_paths(args.java_home)
    version = evidence.command("java-version", [str(java), "-version"])
    text = Path(version["log"]).read_text()
    if version["exitCode"] or not re.search(r'version "17[.\"]', text):
        raise ValueError("actual Java17 required")
    vm_options = ["-Xdump:none"] if "OpenJ9" in text else []
    sources = [ROOT / name for name in (
        "java/vlx-webview-core/src/main/java/io/vlinx/webview/FrameBuffer.java",
        "native/host/src/frame_writer.h", "native/host/src/frame_writer.cc", "native/host/src/platform.h",
        "tools/quality/FrameBoundaryProbe.java", "tools/quality/frame_probe.cc")]
    source_dir = evidence.output / "build/source"
    if args.prepared_source:
        original = {str(p.relative_to(ROOT)): manifest["original"][str(p.relative_to(ROOT))] for p in sources}
    else:
        original = {str(p.relative_to(ROOT)): digest(p) for p in sources}
        for source in sources:
            destination = source_dir / source.relative_to(ROOT)
            destination.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(source, destination)
    copied = {name: digest(source_dir / name) for name in original}
    if not args.prepared_source:
        save(evidence.output / "source-manifest.json", {"original": original, "snapshot": copied})
    if copied != original:
        raise ValueError("source changed while copying")
    classes = evidence.output / "build/classes"
    classes.mkdir(parents=True)
    records = [evidence.command("javac-frames", [str(javac), "--release", "17", "-d", str(classes),
        str(source_dir / "java/vlx-webview-core/src/main/java/io/vlinx/webview/FrameBuffer.java"),
        str(source_dir / "tools/quality/FrameBoundaryProbe.java")])]
    native_dir = source_dir / "native/host/src"
    binary = evidence.output / "build/frame-probe"
    if platform.system() in ("Darwin", "Linux"):
        records.append(evidence.command("native-frames-compile", ["c++", "-std=c++17", "-O1", "-pthread", "-I", str(native_dir),
            str(source_dir / "tools/quality/frame_probe.cc"), str(native_dir / "frame_writer.cc"), "-o", str(binary)]))
    else:
        records.append({"name": "native-frames-compile", "exitCode": 2, "status": "UNVERIFIED", "reason": "POSIX adapter only; Windows needs separate handle/file-share evidence"})
    handoff = evidence.output / "native-frame.shm"
    counts, handoff_evidence = {}, None
    if not args.compile_only and all(record["exitCode"] == 0 for record in records):
        records.append(evidence.command("native-frames", [str(binary), str(handoff)], cwd=evidence.output))
        if handoff.is_file():
            handoff_evidence = {"sha256": digest(handoff), "bytes": handoff.stat().st_size}
            records.append(evidence.command("java-frames", [str(java), "-Xmx256m", *vm_options, "-cp", str(classes),
                "io.vlinx.webview.quality.FrameBoundaryProbe", str(handoff)], cwd=evidence.output))
        else:
            records.append({"name": "java-frames", "exitCode": 2, "status": "UNVERIFIED", "reason": "production native writer did not supply handoff frame"})
        for record in records:
            if record["name"] in ("native-frames", "java-frames") and "log" in record:
                summary = re.findall(r"event=summary passed=(\d+) failed=(\d+) unverified=(\d+)", Path(record["log"]).read_text())
                counts[record["name"]] = [int(value) for value in summary[-1]] if summary else None
    snapshot_changes = [name for name in copied if digest(source_dir / name) != copied[name]]
    working_changes = [name for name in original if digest(ROOT / name) != original[name]]
    compile_pass = all(record["exitCode"] == 0 for record in records[:2])
    complete = set(counts) == {"java-frames", "native-frames"} and all(counts.values())
    complete = complete and sum(counts["java-frames"]) == 10 and sum(counts["native-frames"]) == 9
    failed = snapshot_changes or any(record["exitCode"] not in (0, 2) for record in records)
    status = "FAIL" if failed else "PASS_COMPILE_ONLY" if args.compile_only and compile_pass else "PASS_BOUNDARY" if complete and all(record["exitCode"] == 0 for record in records) else "UNVERIFIED"
    save(evidence.output / "result.json", {"status": status, "commands": records, "counts": counts,
        "runtimeTestsExecuted": 0 if args.compile_only else sum(sum(value) for value in counts.values() if value),
        "snapshotChangesDuringRun": snapshot_changes, "workingTreeChangesDuringRun": working_changes,
        "vmOptions": vm_options, "nativeHandoff": handoff_evidence, "handoffFileRemoved": not handoff.exists(),
        "preparedSource": args.prepared_source, "runnerSha256": digest(__file__),
        "boundary": "production FrameWriter/Open/Recreate/Write/Close and public FrameBuffer; native business dispatch, giant Recreate and real CEF resize are not exercised",
        "artifacts": {str(path.relative_to(evidence.output)): digest(path) for path in (evidence.output / "build").rglob("*") if path.is_file() and "source" not in path.parts}})
    return 1 if status == "FAIL" else 0 if status.startswith("PASS") else 2


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (ValueError, OSError, KeyError) as error:
        logging.getLogger("vlxwebview.quality").error("event=frames status=UNVERIFIED reason=%s", error, exc_info=True)
        sys.exit(2)
