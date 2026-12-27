#!/usr/bin/env python3
"""Reproducible quality commands; absent evidence is UNVERIFIED and exits 2."""
import argparse
import ast
import datetime as dt
import hashlib
import importlib.util
import json
import logging
import os
import platform
import re
import shutil
import subprocess
import sys
import tempfile
import time
import xml.etree.ElementTree as ET
from pathlib import Path

_scope_spec = importlib.util.spec_from_file_location(
    "vlxwebview_quality_process_scope", Path(__file__).with_name("process_scope.py"))
_scope_module = importlib.util.module_from_spec(_scope_spec)
_scope_spec.loader.exec_module(_scope_module)
ProcessScope = _scope_module.ProcessScope

_metric_spec = importlib.util.spec_from_file_location(
    "vlxwebview_quality_process_metrics", Path(__file__).with_name("process_metrics.py"))
_metric_module = importlib.util.module_from_spec(_metric_spec)
_metric_spec.loader.exec_module(_metric_module)

ROOT = Path(__file__).resolve().parents[2]
LOG = logging.getLogger("vlxwebview.quality")
NS = {"m": "http://maven.apache.org/POM/4.0.0"}
AUDIT_OUTPUT_NAMES = {"rows.json", "parity-status.md", "ledger/methods.json", "ledger/types.json", "ledger/progress.json"}
CHILD_ENVIRONMENT_NAMES = ("HOME", "PATH", "LANG", "JAVA_HOME", "TMPDIR")


def ci_child_environment():
    missing = [name for name in CHILD_ENVIRONMENT_NAMES if not os.environ.get(name)]
    if missing:
        raise ValueError("required CI environment names are missing: " + ", ".join(missing))
    return {**{name: os.environ[name] for name in CHILD_ENVIRONMENT_NAMES},
            "PYTHONDONTWRITEBYTECODE": "1"}


def utc():
    return dt.datetime.now(dt.timezone.utc).isoformat()


def digest(path):
    hasher = hashlib.sha256()
    with Path(path).open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            hasher.update(chunk)
    return hasher.hexdigest()


def save(path, value):
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def observe(command, timeout=5):
    """Only run fixed read-only commands here; never record environment or command lines of other processes."""
    try:
        with subprocess.Popen(command, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True) as process:
            try:
                stdout, stderr = process.communicate(timeout=timeout)
            except subprocess.TimeoutExpired:
                process.kill()
                stdout, stderr = process.communicate(timeout=5)
                return {"command": command, "pid": process.pid, "exitCode": 124, "stdout": stdout, "stderr": stderr}
            return {"command": command, "pid": process.pid, "exitCode": process.returncode, "stdout": stdout, "stderr": stderr}
    except (OSError, subprocess.TimeoutExpired) as error:
        return {"command": command, "exitCode": None, "unavailable": type(error).__name__}


def process_tree(root_pid, deadline=None):
    if deadline is None:
        return _metric_module.collect(root_pid, platform.system(), observe)
    remaining_queries = []
    def bounded_observe(command, timeout=5):
        remaining = deadline - time.monotonic()
        if remaining <= 0 or remaining_queries:
            return {"command": command, "exitCode": None, "unavailable": "SAMPLE_ABSOLUTE_DEADLINE"}
        process = None
        try:
            process = subprocess.Popen(command, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
            try:
                stdout, stderr = process.communicate(timeout=min(timeout, remaining))
                return {"command": command, "pid": process.pid, "exitCode": process.returncode,
                        "stdout": stdout, "stderr": stderr}
            except subprocess.TimeoutExpired as original:
                # Reap only this observer within the SAME sampling deadline.
                # The ordinary observer's independent five-second wait is not
                # used while the fixture is held at a phase boundary.
                process.kill()
                remaining = deadline - time.monotonic()
                if remaining > 0:
                    try:
                        stdout, stderr = process.communicate(timeout=remaining)
                        return {"command": command, "pid": process.pid, "exitCode": 124,
                                "actualExitCode": process.returncode, "stdout": stdout, "stderr": stderr}
                    except subprocess.TimeoutExpired as latest:
                        original = latest
                def decoded(value):
                    return value.decode(errors="replace") if isinstance(value, bytes) else value or ""
                actual_exit = process.poll()
                if actual_exit is None:
                    remaining_queries.append({"pid": process.pid, "command": command, "actualExitCode": None})
                return {"command": command, "pid": process.pid, "exitCode": 124,
                        "actualExitCode": actual_exit, "stdout": decoded(original.output),
                        "stderr": decoded(original.stderr), "unavailable": "SAMPLE_ABSOLUTE_DEADLINE"}
        except OSError as error:
            return {"command": command, "pid": process.pid if process else None,
                    "exitCode": None, "unavailable": type(error).__name__}
    result = _metric_module.collect(root_pid, platform.system(), bounded_observe,
                                   budget_seconds=max(0, min(5, deadline - time.monotonic())))
    if platform.system() == "Darwin":
        result["hostMemoryObservation"] = bounded_observe(["vm_stat"], timeout=1)
    result["queryRemainingObserved"] = remaining_queries
    return result



def snapshot(root_pid=None, deadline=None):
    result = {"utc": utc(), "platform": platform.platform(), "machine": platform.machine(),
              "logicalCpu": os.cpu_count(), "disk": dict(zip(("total", "used", "free"), shutil.disk_usage(ROOT))),
              "load": list(os.getloadavg()) if hasattr(os, "getloadavg") else None,
              "processTree": process_tree(root_pid or os.getpid(), deadline)}
    if platform.system() == "Darwin":
        if deadline is None:
            result["memory"] = observe(["vm_stat"])
        else:
            remaining = deadline - time.monotonic()
            result["memory"] = result["processTree"].pop("hostMemoryObservation", {
                "exitCode": None, "unavailable": "SAMPLE_ABSOLUTE_DEADLINE"})
    elif platform.system() == "Linux":
        result["memory"] = Path("/proc/meminfo").read_text()
    return result


class Evidence:
    def __init__(self, output):
        self.output = Path(output).resolve()
        # Logs and compiled snapshots must be ignored, never source-controlled delivery.
        if (ROOT / "target").resolve() not in self.output.parents:
            raise ValueError("output must be a fresh directory below repository target/")
        self.output.mkdir(parents=True, exist_ok=False)
        self.commands = []
        save(self.output / "environment.json", snapshot())

    def _posix_wait(self, process, scope, clock, timeout, sample_interval, record, phase_sampler=None):
        deadline = clock + timeout
        next_sample = time.monotonic() + sample_interval if sample_interval else None
        sample_index = 0
        while process.poll() is None:
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                raise subprocess.TimeoutExpired(record["command"], timeout)
            try:
                process.wait(timeout=min(0.25, remaining))
            except subprocess.TimeoutExpired:
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    raise subprocess.TimeoutExpired(record["command"], timeout)
                if phase_sampler is not None:
                    # Read the ready marker before the independent scope poll;
                    # that poll must not consume the fixture's five-second hold.
                    phase_sampler.tick(process.pid, snapshot, save)
                    remaining = deadline - time.monotonic()
                    if remaining <= 0:
                        raise subprocess.TimeoutExpired(record["command"], timeout)
                if scope is not None:
                    try:
                        scope.refresh(sample_timeout=min(1, remaining))
                    except (OSError, subprocess.SubprocessError) as error:
                        record.setdefault("identitySampleErrors", []).append(type(error).__name__)
                if phase_sampler is None and next_sample is not None and time.monotonic() >= next_sample:
                    save(self.output / "resources" / f"{sample_index:06}.json", snapshot(process.pid))
                    sample_index += 1
                    next_sample = time.monotonic() + sample_interval
        record["exitCode"] = process.returncode
        record["status"] = "EXECUTED" if process.returncode == 0 else "FAIL"
        if phase_sampler is not None:
            record["phaseSampling"] = phase_sampler.finish()

    def _posix_cleanup(self, process, scope, record):
        cleanup_started = time.monotonic()
        deadline = cleanup_started + 5
        remaining = scope.terminate(deadline) if scope is not None else []
        # poll() reaps the command root process without extending the cleanup budget for the observed tree.
        actual_exit = process.poll()
        record["actualExitCode"] = actual_exit
        record["ownedProcessCleanup"] = {
            "status": "OBSERVED_EXITED" if scope is not None and scope.cleanup_verified and actual_exit is not None else "UNVERIFIED",
            "totalBudgetSeconds": 5, "durationSeconds": round(time.monotonic() - cleanup_started, 3),
            "observedIdentities": list(scope.identities.values()) if scope is not None else [],
            "remainingObserved": remaining,
            "rootStillAlive": actual_exit is None,
            "error": scope.cleanup_error if scope is not None else "root identity was not observed",
            "signalAttempts": list(scope.signal_attempts) if scope is not None else None,
            "signalAttemptCounts": {name: sum(item["signal"] == name for item in scope.signal_attempts)
                                    for name in ("SIGTERM", "SIGKILL")} if scope is not None else None,
            "boundary": "Only observed PID/birth/exe identities; ps birth has second precision. Unsampled or immediately detached descendants remain UNVERIFIED."
        }
        if remaining or actual_exit is None or scope is None or not scope.cleanup_verified:
            self.cleanup_blocked = True
            if record.get("exitCode") in (None, 0):
                record.update(exitCode=2, status="UNVERIFIED")

    def command(self, name, argv, timeout=90, cwd=ROOT, env=None, sample_interval=None, phase_sampler=None):
        if getattr(self, "cleanup_blocked", False):
            raise ValueError("previous command still has unresolved owned processes; no further command may start")
        if env is None:
            env = ci_child_environment()
        started = utc()
        clock = time.monotonic()
        log = self.output / (name + ".log")
        record = {"name": name, "command": [str(a) for a in argv], "cwd": str(cwd), "startedUtc": started,
                  "timeoutSeconds": timeout, "log": str(log), "environmentKeys": sorted(env)}
        LOG.info("event=command step=%s status=START timeoutSeconds=%d", name, timeout)
        if phase_sampler is not None:
            phase_sampler.begin(clock, timeout)
        with log.open("wb") as stream:
            try:
                process = subprocess.Popen(argv, cwd=cwd, stdout=stream, stderr=subprocess.STDOUT, env=env, start_new_session=os.name != "nt")
                record["pid"] = process.pid
                scope = None
                if os.name != "nt":
                    try:
                        scope = ProcessScope(process.pid, sample_timeout=min(1, max(0.001, timeout - (time.monotonic() - clock))))
                    except (OSError, subprocess.SubprocessError) as error:
                        record["identitySampleErrors"] = [type(error).__name__]
                    try:
                        save(self.output / (name + "-start.json"), {"record": record, "resources": snapshot(process.pid)})
                        self._posix_wait(process, scope, clock, timeout, sample_interval, record, phase_sampler)
                    except subprocess.TimeoutExpired:
                        record.update(exitCode=124, status="TIMEOUT")
                    finally:
                        self._posix_cleanup(process, scope, record)
                else:
                    self._windows_wait(process, name, argv, clock, timeout, sample_interval, record)
            except OSError as error:
                stream.write((type(error).__name__ + ": " + str(error) + "\n").encode())
                record.update(exitCode=2, status="UNVERIFIED")
        if phase_sampler is not None and "phaseSampling" not in record:
            record["phaseSampling"] = phase_sampler.finish()
        record.update(endedUtc=utc(), durationSeconds=round(time.monotonic()-clock, 3), logSha256=digest(log))
        self.commands.append(record)
        save(self.output / "commands.json", self.commands)
        LOG.info("event=command step=%s status=%s exitCode=%s durationMs=%d", name, record["status"], record["exitCode"], (time.monotonic()-clock)*1000)
        return record

    def _windows_wait(self, process, name, argv, clock, timeout, sample_interval, record):
        # Preserve the original Windows wait, terminate/kill, and timeout behavior.
        save(self.output / (name + "-start.json"), {"record": record, "resources": snapshot(process.pid)})
        try:
            if sample_interval:
                sample_index = 0
                while process.poll() is None:
                    remaining = timeout - (time.monotonic() - clock)
                    if remaining <= 0:
                        raise subprocess.TimeoutExpired(argv, timeout)
                    try:
                        process.wait(timeout=min(sample_interval, remaining))
                    except subprocess.TimeoutExpired:
                        if time.monotonic() - clock >= timeout:
                            raise
                        save(self.output / "resources" / f"{sample_index:06}.json", snapshot(process.pid))
                        sample_index += 1
                record["exitCode"] = process.returncode
            else:
                record["exitCode"] = process.wait(timeout=timeout)
            record["status"] = "EXECUTED" if record["exitCode"] == 0 else "FAIL"
        except subprocess.TimeoutExpired:
            process.terminate()
            try:
                process.wait(timeout=5)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait(timeout=5)
            record.update(exitCode=124, status="TIMEOUT")


def preflight():
    checks = []
    def check(name, result, detail):
        checks.append({"name": name, "status": "PASS" if result else "FAIL", "detail": detail})
    java = ROOT / "java/vlx-webview-core/src/main/java/io/vlinx/webview/protocol/MessageType.java"
    native = ROOT / "native/host/src/protocol.h"
    j_constants = [(name, int(value, 16)) for name, value in re.findall(r"public static final int (\w+) = (0x[0-9A-Fa-f]+);", java.read_text())]
    n_constants = [(name, int(value, 16)) for name, value in re.findall(r"constexpr uint16_t (k\w+) = (0x[0-9A-Fa-f]+);", native.read_text())]
    normalize = lambda name: re.sub(r"[^a-z0-9]", "", name.lower())
    j_map = {normalize(name): value for name, value in j_constants}
    n_map = {normalize(name[1:]): value for name, value in n_constants}
    check("protocol-constants", bool(j_map) and j_map == n_map, {"javaCount": len(j_constants), "nativeCount": len(n_constants),
          "differences": sorted(set(j_map.items()) ^ set(n_map.items()))})
    for name, constants in (("java", j_constants), ("native", n_constants)):
        check(name + "-unique-message-ids", len({value for _, value in constants}) == len(constants), len(constants))
    message = (java.parent / "Message.java").read_text()
    check("protocol-header-and-limit", "HEADER_SIZE = 10" in message and "kHeaderSize = 10" in native.read_text()
          and "MAX_BODY_SIZE = 16 * 1024 * 1024" in message and "kMaxBodySize = 16 * 1024 * 1024" in native.read_text(), "10-byte header, 16MiB current bound; nonmatching declarations require explicit adaptation")
    pom = ET.parse(ROOT / "java/vlx-webview-core/pom.xml").getroot()
    check("core-declares-zero-dependencies", not pom.findall(".//m:dependencies/m:dependency", NS), "Does not replace Maven enforcer or effective dependency evidence")
    parent = ET.parse(ROOT / "java/pom.xml").getroot()
    check("java-release-17", parent.findtext("m:properties/m:maven.compiler.release", namespaces=NS) == "17", "Declared baseline")
    compose = ET.parse(ROOT / "java/vlx-webview-compose/pom.xml").getroot()
    incremental = compose.findtext("m:properties/m:kotlin.compiler.incremental", namespaces=NS) or parent.findtext("m:properties/m:kotlin.compiler.incremental", namespaces=NS)
    check("compose-explicit-incremental", incremental == "true", {"declared": incremental, "runtime": "UNVERIFIED until plugin and two builds are observed"})
    lock = json.loads((ROOT / "native/host/cef-build/cef-lock.json").read_text())
    patch_dir = ROOT / "native/host/cef-build/patches"
    for patch in lock["patches"]:
        candidate = patch_dir / patch["scope"] / patch["file"]
        if not candidate.is_file():
            candidate = patch_dir / patch["file"]
        check("cef-patch-" + patch["file"], candidate.is_file() and digest(candidate) == patch["sha256"], {"path": str(candidate), "scope": patch["scope"]})
    ci_names = (".github", ".gitlab-ci.yml", ".gitea", ".forgejo", ".woodpecker.yml", "Jenkinsfile")
    return {"utc": utc(), "checks": checks, "passCount": sum(c["status"] == "PASS" for c in checks),
            "failCount": sum(c["status"] == "FAIL" for c in checks), "cefLockedVersion": lock["cef"]["version"],
            "cefSupportedVersion": "UNVERIFIED: current authoritative support evidence and runtime manifest required",
            "ciConfigFound": [name for name in ci_names if (ROOT / name).exists()],
            "externalCi": "UNVERIFIED: no runner execution was requested by this command",
            "sourceHashes": {str(p.relative_to(ROOT)): digest(p) for p in [java, native, java.parent / "Message.java", ROOT / "java/pom.xml", ROOT / "java/vlx-webview-compose/pom.xml", ROOT / "native/host/cef-build/cef-lock.json"]}}


def java_paths(java_home):
    home = Path(java_home).resolve()
    suffix = ".exe" if os.name == "nt" else ""
    return home / ("bin/java"+suffix), home / ("bin/javac"+suffix)


def compile_tools(args, evidence):
    java, javac = java_paths(args.java_home)
    version = evidence.command("java-version", [str(java), "-version"])
    if version["exitCode"] or not re.search(r'version "17[.\"]', Path(version["log"]).read_text()):
        return 2
    sources = list((ROOT / "java/vlx-webview-core/src/main/java").rglob("*.java"))
    sources += list((ROOT / "tools/quality").glob("*.java")) + [ROOT / "tools/quality/native_probe.cc"]
    sources += [ROOT / "native/host/src" / name for name in ("protocol.h", "protocol.cc", "control_channel.h", "control_channel.cc", "platform.h")]
    original = {str(p.relative_to(ROOT)): digest(p) for p in sources}
    source_dir = evidence.output / "build/source"
    for source in sources:
        destination = source_dir / source.relative_to(ROOT)
        destination.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(source, destination)
    copied = {name: digest(source_dir / name) for name in original}
    save(evidence.output / "source-manifest.json", {"original": original, "snapshot": copied})
    if original != copied:
        raise ValueError("source changed while copying")
    classes = evidence.output / "build/classes"
    classes.mkdir(parents=True)
    records = [evidence.command("javac-tools", [str(javac), "--release", "17", "-d", str(classes)] + [str(source_dir / p.relative_to(ROOT)) for p in sources if p.suffix == ".java"], timeout=90)]
    if platform.system() in ("Darwin", "Linux"):
        native_dir = source_dir / "native/host/src"
        records.append(evidence.command("native-compile", ["c++", "-std=c++17", "-O1", "-pthread", "-I", str(native_dir),
                     str(source_dir / "tools/quality/native_probe.cc"), str(native_dir / "protocol.cc"), str(native_dir / "control_channel.cc"), "-o", str(evidence.output / "build/native-probe")]))
    else:
        records.append({"name": "native-compile", "exitCode": 2, "status": "UNVERIFIED"})
    changed = [name for name in original if original[name] != digest(ROOT / name)]
    status = "FAIL" if any(record["exitCode"] not in (0, 2) for record in records) else "UNVERIFIED" if changed or any(record["exitCode"] == 2 for record in records) else "PASS_COMPILE_ONLY"
    save(evidence.output / "result.json", {"status": status, "records": records, "sourcesChangedDuringRun": changed,
         "runtimeTestsExecuted": 0, "artifacts": {str(p.relative_to(evidence.output)): digest(p) for p in (evidence.output / "build").rglob("*") if p.is_file() and "source" not in p.parts}})
    return 1 if status == "FAIL" else 2 if status == "UNVERIFIED" else 0


def protocol(args, evidence):
    java, javac = java_paths(args.java_home)
    version = evidence.command("java-version", [str(java), "-version"])
    text = Path(version["log"]).read_text()
    if version["exitCode"] or not re.search(r'version "17[.\"]', text):
        save(evidence.output / "result.json", {"status": "UNVERIFIED", "reason": "actual Java17 required"})
        return 2
    sources = list((ROOT / "java/vlx-webview-core/src/main/java/io/vlinx/webview/protocol").glob("*.java"))
    # HostChannel pulls in higher-level browser services; this probe uses production ControlChannel directly.
    sources = [p for p in sources if p.name != "HostChannel.java" and p.name != "Results.java"]
    sources += [ROOT / "java/vlx-webview-core/src/main/java/io/vlinx/webview/FrameBuffer.java",
                ROOT / "native/host/src/protocol.h", ROOT / "native/host/src/protocol.cc",
                ROOT / "native/host/src/control_channel.h", ROOT / "native/host/src/control_channel.cc", ROOT / "native/host/src/platform.h",
                ROOT / "tools/quality/ProtocolProbe.java", ROOT / "tools/quality/native_probe.cc"]
    if args.diagnostics:
        sources.append(ROOT / "tools/quality/ProtocolDiagnosticsProbe.java")
    original = {str(p.relative_to(ROOT)): digest(p) for p in sources}
    source_dir = evidence.output / "build/source"
    for source in sources:
        destination = source_dir / source.relative_to(ROOT)
        destination.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(source, destination)
    copied = {name: digest(source_dir / name) for name in original}
    save(evidence.output / "source-manifest.json", {"original": original, "snapshot": copied})
    if original != copied:
        save(evidence.output / "result.json", {"status": "UNVERIFIED", "reason": "source changed while copying"})
        return 2
    classes = evidence.output / "build/classes"
    classes.mkdir(parents=True)
    compiled = evidence.command("javac", [str(javac), "--release", "17", "-d", str(classes)] + [str(source_dir / p.relative_to(ROOT)) for p in sources if p.suffix == ".java"])
    checks = []
    if compiled["exitCode"] == 0:
        # Malicious lengths may trigger OOM; OpenJ9 dumps the whole process by default, so restrict diagnostic dumps for this probe.
        vm_options = ["-Xdump:none"] if "OpenJ9" in text else []
        checks.append(evidence.command("java-protocol", [str(java), "-Xmx256m", *vm_options, "-cp", str(classes), "io.vlinx.webview.quality.ProtocolProbe"], cwd=evidence.output))
        if args.diagnostics:
            checks.append(evidence.command("java-diagnostics", [str(java), "-Xmx256m", *vm_options, "-cp", str(classes), "io.vlinx.webview.quality.ProtocolDiagnosticsProbe"], cwd=evidence.output))
    else:
        checks.append(compiled)
    if platform.system() in ("Darwin", "Linux"):
        native_dir = source_dir / "native/host/src"
        binary = evidence.output / "build/native-probe"
        built = evidence.command("native-compile", ["c++", "-std=c++17", "-O1", "-pthread", "-I", str(native_dir),
                               str(source_dir / "tools/quality/native_probe.cc"), str(native_dir / "protocol.cc"), str(native_dir / "control_channel.cc"), "-o", str(binary)])
        checks.append(evidence.command("native-protocol", [str(binary)]) if built["exitCode"] == 0 else built)
    else:
        checks.append({"name": "native-protocol", "status": "UNVERIFIED", "exitCode": 2, "reason": "POSIX harness; Windows adapter not implemented"})
    after = {str(p.relative_to(ROOT)): digest(p) for p in sources}
    snapshot_after = {name: digest(source_dir / name) for name in original}
    counts = {}
    for record in checks:
        if "log" in record:
            matches = re.findall(r"(?:event=)?summary passed=(\d+) failed=(\d+) unverified=(\d+)", Path(record["log"]).read_text())
            counts[record["name"]] = [int(n) for n in matches[-1]] if matches else None
    changed = [name for name in copied if copied[name] != snapshot_after[name]]
    working_changed = [name for name in original if original[name] != after[name]]
    result = {"status": "FAIL" if changed or any(r["exitCode"] not in (0, 2) for r in checks) else "UNVERIFIED" if any(r["exitCode"] == 2 for r in checks) or len(counts) != (3 if args.diagnostics else 2) or any(value is None for value in counts.values()) else "PASS",
              "checks": checks, "counts": counts, "sourcesChangedDuringRun": changed,
              "workingTreeChangesDuringRun": working_changed,
              "sourceIntegrityScope": "Executed immutable build/source snapshot; later owner edits to the original checkout are recorded separately",
              "boundary": "Production IPC and shared-memory API, no CEF process, UI or automatic recovery",
              "artifacts": {str(p.relative_to(evidence.output)): digest(p) for p in (evidence.output / "build").rglob("*") if p.is_file() and "source" not in p.parts}}
    save(evidence.output / "result.json", result)
    return {"PASS": 0, "FAIL": 1, "UNVERIFIED": 2}[result["status"]]


def require_lease(path, resource):
    leases = json.loads(Path(path).read_text())
    entry = leases.get("resources", {}).get(resource, {})
    if entry.get("owner") != "E" or entry.get("state") != "granted":
        raise ValueError(f"E does not hold granted lease for {resource}")


def bundle_inventory(directory):
    """Hash actual bundle files and symlink targets; do not follow directory links twice."""
    root = Path(directory).resolve()
    if not root.is_dir():
        raise ValueError("bundle root is not a directory")
    inventory = {}
    for path in sorted(root.rglob("*")):
        name = str(path.relative_to(root))
        if path.is_symlink():
            # Preserve even unused broken links as literal inventory entries.
            # The owner separately identifies the resolved runtime artifacts below.
            inventory[name] = {"kind": "symlink", "target": os.readlink(path)}
        elif path.is_file():
            inventory[name] = {"kind": "file", "bytes": path.stat().st_size, "sha256": digest(path)}
    return inventory


def verify_host_bundle(manifest):
    host = Path(manifest["host"]).resolve()
    if not host.is_file() or digest(host) != manifest["sha256"]:
        raise ValueError("host binary does not match the frozen owner manifest")
    if not manifest.get("cefVersion") or manifest.get("sandbox") is not True:
        raise ValueError("host manifest must identify CEF and default sandbox evidence")
    if not manifest.get("bundleRoot") or not manifest.get("bundleInventory"):
        raise ValueError("complete host/helpers/framework/resources bundle inventory is required")
    root = Path(manifest["bundleRoot"]).resolve()
    if not host.is_relative_to(root):
        raise ValueError("host is outside the approved bundle")
    actual = bundle_inventory(root)
    if actual != manifest["bundleInventory"]:
        raise ValueError("bundle differs from the frozen owner manifest")
    artifacts = manifest.get("runtimeArtifacts", [])
    if not {"host", "helper", "framework", "resource"} <= {item.get("kind") for item in artifacts}:
        raise ValueError("owner must identify actual host/helper/framework/resource artifacts")
    for item in artifacts:
        path = Path(item["path"]).resolve()
        if not path.is_file() or digest(path) != item["sha256"]:
            raise ValueError("runtime artifact differs from the owner manifest: " + str(path))
    return actual


def lifecycle(args, evidence):
    source_dir = evidence.output / "build/source"
    if args.prepared_source:
        prepared = json.loads((evidence.output / "source-manifest.json").read_text())
        original = prepared["original"]
        sources = [ROOT / name for name in original]
    else:
        sources = sorted((ROOT / "java/vlx-webview-core/src/main/java").rglob("*.java")) + [ROOT / "tools/quality/LifecycleProbe.java"]
        original = {str(p.relative_to(ROOT)): digest(p) for p in sources}
        for source in sources:
            destination = source_dir / source.relative_to(ROOT)
            destination.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(source, destination)
    copied = {name: digest(source_dir / name) for name in original}
    after_copy = prepared["afterCopy"] if args.prepared_source else {str(p.relative_to(ROOT)): digest(p) for p in sources}
    if not args.prepared_source:
        save(evidence.output / "source-manifest.json", {"original": original, "snapshot": copied, "afterCopy": after_copy})
    if original != copied or copied != after_copy:
        raise ValueError("source changed while copying")
    if not args.prepared_source:
        save(evidence.output / "source-copy-ready.json", {"utc": utc(), "state": "COPIED_NOT_COMPILED_NOT_EXECUTED", "sourceCount": len(copied)})
    if args.prepare_only:
        return 0
    require_lease(args.lease_file, "global-acceptance")
    if not args.host_manifest:
        raise ValueError("actual lifecycle execution requires an approved complete host manifest")
    manifest = json.loads(Path(args.host_manifest).read_text())
    host = Path(manifest["host"]).resolve()
    verify_host_bundle(manifest)
    if args.duration >= 86400 and not manifest.get("supportedEvidence"):
        raise ValueError("24h run requires supported CEF evidence and an approved stable artifact")
    save(evidence.output / "host-manifest.json", manifest)
    runtime = Path(args.runtime_directory).resolve() if args.runtime_directory else evidence.output / "runtime"
    if args.runtime_directory and not Path(args.runtime_directory).is_absolute():
        raise ValueError("runtime directory must be an absolute, fresh task-owned path")
    allowed_roots = [(ROOT / "target").resolve(), Path(tempfile.gettempdir()).resolve(), Path("/tmp").resolve()]
    if not any(root in runtime.parents for root in allowed_roots) or runtime.exists():
        raise ValueError("runtime directory must be new and below target/ or a temporary root")
    # BrowserOptions currently generates a 13-digit timestamp and eight UUID characters.
    socket_example = runtime / "1234567890123-abcdefgh" / "control.sock"
    socket_limit = 103 if sys.platform == "darwin" else 107
    socket_bytes = len(str(socket_example).encode("utf-8"))
    if socket_bytes > socket_limit:
        raise ValueError("runtime directory would exceed the platform socket path limit; provide --runtime-directory with an approved short temporary path")
    policy_path = Path(args.resource_policy).resolve(strict=True) if args.resource_policy else None
    if args.duration >= 86400 and policy_path is None:
        raise ValueError("24h run requires a preregistered matching resource policy")
    config = {"runtimeDirectory": str(runtime), "socketPathExample": str(socket_example),
         "socketPathBytes": socket_bytes, "socketPathLimitBytes": socket_limit, "hostOutput": "inherited into lifecycle.log",
         "durationSeconds": args.duration, "instances": args.instances, "warmupCycles": args.warmup_cycles, "steadyCycles": args.steady_cycles,
         "resourcePolicySha256": digest(policy_path) if policy_path else None}
    config["phaseSampling"] = bool(args.phase_sampling)
    config["lifecycleClassEvidence"] = True
    save(evidence.output / "execution-config.json", config)
    java, javac = java_paths(args.java_home)
    version = evidence.command("java-version", [str(java), "-version"])
    if version["exitCode"] or not re.search(r'version "17[.\"]', Path(version["log"]).read_text()):
        return 2
    java_identity = {"binarySha256": digest(java),
                     "version": re.search(r'version "([^\"]+)"', Path(version["log"]).read_text())[1]}
    measurement_tools = {name: digest(Path(__file__).with_name(name))
                         for name in ("run.py", "process_scope.py", "resources.py", "process_metrics.py")}
    phase_sampler = None
    if args.phase_sampling:
        if os.name == "nt":
            raise ValueError("coordinated phase sampling is POSIX-only; Windows adapter remains unchanged")
        phase_path = Path(__file__).with_name("phase_sampling.py")
        phase_spec = importlib.util.spec_from_file_location("vlxwebview_quality_phase_sampling", phase_path)
        phase_module = importlib.util.module_from_spec(phase_spec)
        phase_spec.loader.exec_module(phase_module)
        phase_sampler = phase_module.PhaseSampler(evidence.output, args.duration)
        measurement_tools["phase_sampling.py"] = digest(phase_path)
    classes = evidence.output / "build/classes"
    classes.mkdir(parents=True)
    compiled = evidence.command("javac-lifecycle", [str(javac), "--release", "17", "-d", str(classes)] + [str(source_dir / p.relative_to(ROOT)) for p in sources], timeout=90)
    if compiled["exitCode"]:
        return 1
    class_spec = importlib.util.spec_from_file_location("vlxwebview_quality_class_identity", Path(__file__).with_name("class_identity.py"))
    class_module = importlib.util.module_from_spec(class_spec)
    class_spec.loader.exec_module(class_module)
    class_before = class_module.inventory(classes)
    save(evidence.output / "lifecycle-classes-before.json", class_before)
    if class_before["status"] != "PASS_JAVA17_CLASSES":
        save(evidence.output / "result.json", {"status": "FAIL", "compiledClassEvidence": class_before,
             "boundary": "Class input guard failed before lifecycle execution", "runtimeTestsExecuted": 0})
        return 1
    measurement_tools["class_identity.py"] = digest(Path(__file__).with_name("class_identity.py"))
    binding = {"sourceManifestSha256": digest(evidence.output / "source-manifest.json"),
               "hostManifestSha256": digest(evidence.output / "host-manifest.json"),
               "javaIdentity": java_identity, "platform": platform.platform(),
               "measurementTools": measurement_tools, "compiledClasses": class_module.binding(class_before),
               "instances": args.instances,
               "warmupCycles": args.warmup_cycles, "steadyCycles": args.steady_cycles}
    save(evidence.output / "resource-binding.json", binding)
    resource_spec = importlib.util.spec_from_file_location("vlxwebview_quality_resources", Path(__file__).with_name("resources.py"))
    resource_module = importlib.util.module_from_spec(resource_spec)
    resource_spec.loader.exec_module(resource_module)
    if policy_path is not None:
        policy = json.loads(policy_path.read_text())
        if policy.get("binding") != binding or not policy.get("baselineEvidence") or not policy.get("rationale"):
            raise ValueError("resource policy must match fixed inputs and identify actual baseline evidence")
        limits = policy.get("closedAfterGcMaximum", {})
        if (set(limits) != {"heapBytes", "mappedBytes", "fd", "threads", "liveOwnedProcesses"}
                or any(type(value) is not int or value < 0 for value in limits.values())
                or type(policy.get("observedTreeRssMaximumBytes")) is not int
                or policy["observedTreeRssMaximumBytes"] < 0):
            raise ValueError("resource policy requires explicit nonnegative metric bounds")
        baseline_errors = resource_module.baseline_evidence_errors(policy, binding)
        if baseline_errors:
            raise ValueError("; ".join(baseline_errors))
    vm_options = ["-Xdump:none"] if "OpenJ9" in Path(version["log"]).read_text() else []
    argv = [str(java), "-Xmx256m", *vm_options, "-Djava.awt.headless=true", "-cp", str(classes), "io.vlinx.webview.quality.LifecycleProbe",
            str(host), str(runtime), str(args.duration), str(args.instances), str(args.warmup_cycles), str(args.steady_cycles)]
    if phase_sampler is not None:
        argv.append(str(phase_sampler.directory))
    record = evidence.command("lifecycle", argv, timeout=args.duration + 180, sample_interval=30, cwd=evidence.output, phase_sampler=phase_sampler)
    class_after = class_module.inventory(classes)
    save(evidence.output / "lifecycle-classes-after.json", class_after)
    text = Path(record["log"]).read_text()
    summary = re.search(r"event=summary status=(\w+).*elapsedSeconds=(\d+) cycles=(\d+) operations=(\d+) hostFaults=(\d+) rendererFaults=(\d+) idleResumes=(\d+) continuous24h=(true|false)", text)
    result = {"status": "FAIL" if record["exitCode"] else "UNVERIFIED", "command": record,
              "javaIdentity": java_identity, "platform": binding["platform"], "measurementTools": measurement_tools,
              "durationRequestedSeconds": args.duration, "instances": args.instances,
              "warmupCyclesRequired": args.warmup_cycles, "steadyCyclesRequired": args.steady_cycles,
              "resourceVerdict": "UNVERIFIED: trend must be judged against a frozen steady-state baseline, not exit code",
              "boundary": "CEF internal integration, controlled custom-scheme networking; no HTTP coverage or four-toolkit UI claim",
              "sourcesChangedDuringRun": [name for name in copied if copied[name] != digest(source_dir / name)],
              "workingTreeChangesDuringRun": [name for name in original if original[name] != digest(ROOT / name)],
              "hostChangedDuringRun": digest(host) != manifest["sha256"],
              "bundleChangedDuringRun": bundle_inventory(manifest["bundleRoot"]) != manifest["bundleInventory"]}
    result["measurementToolsChangedDuringRun"] = [name for name, value in measurement_tools.items()
                                                if digest(Path(__file__).with_name(name)) != value]
    result["compiledClasses"] = binding["compiledClasses"]
    result["compiledClassesChangedDuringRun"] = class_after != class_before
    result["preparedSource"] = args.prepared_source
    if summary:
        result["summary"] = {"status": summary[1], "elapsedSeconds": int(summary[2]), "cycles": int(summary[3]), "operations": int(summary[4]),
                             "hostFaults": int(summary[5]), "rendererFaults": int(summary[6]), "idleResumes": int(summary[7]), "continuous24h": summary[8] == "true"}
        if record["exitCode"] == 0 and not result["hostChangedDuringRun"] and not result["bundleChangedDuringRun"] and not result["sourcesChangedDuringRun"]:
            result["status"] = "SCENARIOS_PASS"
    if (result["hostChangedDuringRun"] or result["bundleChangedDuringRun"] or result["sourcesChangedDuringRun"]
            or result["measurementToolsChangedDuringRun"] or result["compiledClassesChangedDuringRun"]):
        result["status"] = "FAIL"
    if policy_path is not None and digest(policy_path) != config["resourcePolicySha256"]:
        result["status"] = "FAIL"
        result["resourcePolicyChangedDuringRun"] = True
    save(evidence.output / "lifecycle-measurements.json", result)
    resource_result = resource_module.analyze(evidence.output, policy_path)
    save(evidence.output / "resource-analysis.json", resource_result)
    result["resourceVerdict"] = resource_result["status"]
    result["resourceAnalysisSha256"] = digest(evidence.output / "resource-analysis.json")
    if resource_result["status"] == "FAIL":
        result["status"] = "FAIL"
    if args.duration >= 86400:
        measured = result.get("summary", {})
        if (not measured.get("continuous24h") or measured.get("elapsedSeconds", 0) < 86400
                or record.get("durationSeconds", 0) < 86400):
            result["status"] = "FAIL"
            result["continuous24hCompletionMissing"] = True
    save(evidence.output / "result.json", result)
    return 1 if result["status"] == "FAIL" else 0 if result["status"] == "SCENARIOS_PASS" and resource_result["status"] == "PASS_BOUNDED_RESOURCES" else 2


def ci_probe_result(record, path, expected_status, expected_counts, result_key=None):
    if result_key is not None and (not isinstance(result_key, list) or not result_key
                                   or not all(isinstance(key, str) and key for key in result_key)):
        raise ValueError("probeResultKey must be a nonempty array of object keys")
    result = json.loads(Path(path).read_text()) if Path(path).is_file() else None
    actual = result
    envelopes = []
    for key in result_key or []:
        if not isinstance(actual, dict):
            actual = None
            break
        envelopes.append(actual)
        actual = actual.get(key)
    integrity_fields = ("sourcesChangedDuringRun", "snapshotChangesDuringRun")
    objects = [item for item in [*envelopes, actual] if isinstance(item, dict)]
    failed = (record["exitCode"] not in (0, 2)
              or any(item.get("status") == "FAIL" or any(item.get(key) for key in integrity_fields)
                     for item in objects)
              or any(item.get("exitCode") not in (None, 0, 2) for item in envelopes))
    if failed:
        status = "FAIL"
    elif (record["exitCode"] == 0 and all(item.get("exitCode") == 0 for item in envelopes)
          and isinstance(actual, dict) and actual.get("status") == expected_status
          and actual.get("counts") == expected_counts):
        status = "PASS"
    else:
        status = "UNVERIFIED"
    return {"status": status, "command": record, "resultPath": str(path),
            "resultSha256": digest(path) if result is not None else None,
            "expectedCounts": expected_counts, "actualResult": result,
            "probeResultKey": result_key, "selectedResult": actual}


def ci_probes(args, evidence, env):
    require_lease(args.lease_file, "global-acceptance")
    common = ["--java-home", args.java_home]
    directory = ROOT / "tools/quality"
    output = evidence.output / "protocol"
    record = evidence.command("protocol-runtime", [sys.executable, str(directory / "run.py"), "protocol", *common, "--output", str(output)], timeout=600, env=env)
    results = {"protocol": ci_probe_result(record, output / "result.json", "PASS", {"java-protocol": [23, 0, 0], "native-protocol": [10, 0, 0]})}
    output = evidence.output / "frames"
    record = evidence.command("frames-runtime", [sys.executable, str(directory / "frames.py"), *common, "--lease-file", args.lease_file, "--output", str(output)], timeout=600, env=env)
    results["frames"] = ci_probe_result(record, output / "result.json", "PASS_BOUNDARY", {"java-frames": [10, 0, 0], "native-frames": [9, 0, 0]})
    output = evidence.output / "diagnostics"
    diagnostic = [sys.executable, str(directory / "diagnostics.py"), *common, "--lease-file", args.lease_file, "--output", str(output)]
    prepared = evidence.command("diagnostics-prepare", [*diagnostic, "--mode", "prepare"], timeout=120, env=env)
    if prepared["exitCode"] == 0:
        record = evidence.command("diagnostics-runtime", [*diagnostic, "--mode", "execute"], timeout=240, env=env)
        results["diagnostics"] = ci_probe_result(record, output / "result.json", "PASS_DIAGNOSTICS", [3, 0, 0])
        results["diagnostics"]["prepareCommand"] = prepared
    else:
        results["diagnostics"] = {"status": "UNVERIFIED" if prepared["exitCode"] == 2 else "FAIL", "prepareCommand": prepared,
                                  "reason": "diagnostic source preparation did not complete; no runtime claimed"}
    return results


def ci_argument(value, args, evidence):
    for key, replacement in {"root": str(ROOT), "output": str(evidence.output),
                             "javaHome": str(Path(args.java_home).resolve()), "leaseFile": str(Path(args.lease_file).resolve()),
                             "grant": getattr(args, "grant", None) or ""}.items():
        value = value.replace("{" + key + "}", replacement)
    return value


def ci_audit_owner_hashes_valid(expected_outputs):
    return (isinstance(expected_outputs, dict) and set(expected_outputs) == AUDIT_OUTPUT_NAMES
            and all(isinstance(value, str) and re.fullmatch(r"[0-9a-f]{64}", value)
                    for value in expected_outputs.values()))


def ci_audit_evidence(directory, expected_counts, expected_outputs=None):
    directory = Path(directory)
    paths = [directory / name for name in ("commands.json", "verify.stdout", "outputs.json", "inputs.json")]
    if not all(path.is_file() for path in paths):
        return {"status": "UNVERIFIED", "reason": "complete audit generation sidecars are missing", "directory": str(directory)}
    commands, verification, outputs, inputs = [json.loads(path.read_text()) for path in paths]
    scripts = [Path(command["argv"][1]).name for command in commands]
    expected_scripts = ["check_rules.py", "gen.py", "ledger.py", "mkdoc.py", "verify.py"]
    command_ok = scripts == expected_scripts and all(command.get("exitCode") == 0 for command in commands)
    verification_ok = verification.get("result") in ("static consistency passed; does not prove semantic or behavioral parity", "PASS") and all(verification.get(key) == value for key, value in expected_counts.items())
    output_names = AUDIT_OUTPUT_NAMES
    output_checks = {name: (directory / name).is_file() and digest(directory / name) == outputs.get(name) for name in output_names}
    owner_checks = None
    owner_ok = True
    if expected_outputs is not None:
        owner_valid = ci_audit_owner_hashes_valid(expected_outputs)
        owner_checks = {name: outputs.get(name) == expected_outputs[name] for name in output_names} if owner_valid else {}
        owner_ok = owner_valid and all(owner_checks.values())
    missing_logs = [str(directory / command[stream]) for command in commands for stream in ("stdout", "stderr") if not (directory / command[stream]).is_file()]
    return {"status": "PASS" if command_ok and verification_ok and set(outputs) == output_names and all(output_checks.values()) and owner_ok and not missing_logs and inputs else "FAIL",
            "directory": str(directory), "commands": commands, "verification": verification,
            "outputs": outputs, "outputHashChecks": output_checks, "missingLogs": missing_logs,
            "ownerExpectedOutputHashes": expected_outputs, "ownerOutputHashChecks": owner_checks,
            "ownerExpectedOutputsMatched": owner_ok if expected_outputs is not None else None,
            "sidecars": {str(path): digest(path) for path in paths},
            "boundary": "static consistency only; review progress and mapping categories are not behavior completion gates"}


def ci_stage(name, entry, args, evidence, env):
    if not entry:
        return {"status": "UNVERIFIED", "reason": "owner must provide exact command, expected output and lease"}
    if "commands" in entry:
        commands = entry["commands"]
        if not isinstance(commands, list) or not commands:
            raise ValueError("CI command group must be a nonempty array")
        if entry.get("requiresExpectedAuditOutputs") and not all(
                ci_audit_owner_hashes_valid(command.get("expectedAuditOutputs")) for command in commands):
            return {"status": "UNVERIFIED", "reason": "owner's five expected audit output hashes are not supplied; command group not executed"}
        input_file, fixed_inputs, before = None, None, None
        if entry.get("requiresInputManifest"):
            input_name = entry.get("inputManifest")
            if not input_name or not Path(ci_argument(input_name, args, evidence)).is_file():
                return {"status": "UNVERIFIED", "reason": "owner's fixed input manifest is not supplied; command group not executed"}
            input_file = Path(ci_argument(input_name, args, evidence))
            input_sha = digest(input_file)
            fixed_inputs = json.loads(input_file.read_text())["files"]
            if not isinstance(fixed_inputs, dict) or not fixed_inputs:
                raise ValueError("fixed input manifest requires a nonempty path-to-SHA256 files object")
            before = {path: digest(ci_argument(path, args, evidence)) if Path(ci_argument(path, args, evidence)).is_file() else None for path in fixed_inputs}
            if before != fixed_inputs:
                return {"status": "FAIL", "reason": "fixed inputs do not match before execution", "inputManifest": str(input_file), "expected": fixed_inputs, "actual": before}
        children = []
        for index, command in enumerate(commands):
            children.append(ci_stage(name + "-" + str(index + 1), command, args, evidence, env))
            if entry.get("stopOnFailure") and children[-1]["status"] != "PASS":
                break
        status = "FAIL" if any(child["status"] == "FAIL" for child in children) else "PASS" if all(child["status"] == "PASS" for child in children) else "UNVERIFIED"
        result = {"status": status, "commands": children}
        if entry.get("requireEqualAuditOutputs"):
            outputs = [child.get("auditEvidence", {}).get("outputs") for child in children]
            result["equalAuditOutputs"] = bool(outputs) and all(output and output == outputs[0] for output in outputs)
            if status == "PASS" and not result["equalAuditOutputs"]:
                result["status"] = "FAIL"
        if fixed_inputs is not None:
            after = {path: digest(ci_argument(path, args, evidence)) if Path(ci_argument(path, args, evidence)).is_file() else None for path in fixed_inputs}
            result["inputIntegrity"] = {"manifest": str(input_file), "manifestSha256": input_sha, "before": before, "after": after,
                                        "manifestUnchanged": digest(input_file) == input_sha, "inputsUnchanged": after == fixed_inputs}
            if after != fixed_inputs or not result["inputIntegrity"]["manifestUnchanged"]:
                result["status"] = "FAIL"
        return result
    argv = entry.get("argv")
    if not isinstance(argv, list) or not argv or not all(isinstance(value, str) for value in argv):
        raise ValueError("CI stage argv must be a nonempty string array")
    argv = [ci_argument(value, args, evidence) for value in argv]
    if any("robot" in value.lower() for value in argv):
        raise ValueError("Robot mode is forbidden")
    if any(re.search(r"^(?:--?)(?:authorization|password|api[_-]?key|cookie)(?:=|$)|^Bearer\s", value, re.I) for value in argv):
        raise ValueError("credential-bearing command arguments must not be recorded in CI evidence")
    record = evidence.command(name, argv, timeout=entry.get("timeoutSeconds", 900), env=env,
                              cwd=ci_argument(entry.get("cwd", "{root}"), args, evidence))
    actual = Path(record["log"]).read_text()
    expected = entry.get("requiredPatterns", [])
    missing = [pattern for pattern in expected if not re.search(pattern, actual)]
    result = {"status": "UNVERIFIED" if record["exitCode"] == 2 else "FAIL" if record["exitCode"] != 0 or missing else "PASS" if expected else "UNVERIFIED",
              "command": record, "missingPatterns": missing}
    if entry.get("auditGeneration"):
        audit = ci_audit_evidence(ci_argument(entry["auditGeneration"], args, evidence), entry["structuralCounts"],
                                  entry.get("expectedAuditOutputs"))
        result["auditEvidence"] = audit
        if record["exitCode"] == 0:
            result["status"] = "FAIL" if missing else audit["status"]
    if entry.get("probeResult"):
        probe = ci_probe_result(record, ci_argument(entry["probeResult"], args, evidence),
                                entry["probeStatus"], entry["probeCounts"], entry.get("probeResultKey"))
        result["probeEvidence"] = probe
        result["status"] = "FAIL" if missing else probe["status"]
    return result


def ci_maven_evidence(first_log, second_log):
    """Bind dependency and incremental evidence to the module that executed it."""
    def module_blocks(text, plugin, module):
        clean = re.sub(r"\x1b\[[0-9;]*m", "", text)
        pattern = (r"(?ms)^\[INFO\] --- " + re.escape(plugin)
                   + r":[^\n]* @ " + re.escape(module)
                   + r" ---\n(.*?)(?=^\[INFO\] --- |\Z)")
        return re.findall(pattern, clean)

    core_blocks = module_blocks(first_log, "maven-enforcer-plugin", "vlx-webview-core")
    core_lines = [line for block in core_blocks for line in block.splitlines()
                  if re.search(r"BannedDependencies\s+passed\b", line)]
    first_compose = module_blocks(first_log, "kotlin-maven-plugin", "vlx-webview-compose")
    second_compose = module_blocks(second_log, "kotlin-maven-plugin", "vlx-webview-compose")
    first_counts = [int(count) for block in first_compose
                    for count in re.findall(r"Compiled (\d+) Kotlin files using incremental compiler", block)]
    second_counts = [int(count) for block in second_compose
                     for count in re.findall(r"Compiled (\d+) Kotlin files using incremental compiler", block)]
    plugin_enabled = any(re.search(r"\bmyIncremental\s*=\s*true\b", block)
                         for block in second_compose)
    return {"coreEnforcerObserved": bool(core_blocks), "coreDependencyPassLines": core_lines,
            "composeFirstCompiledCounts": first_counts, "composeSecondCompiledCounts": second_counts,
            "composePluginReadIncrementalTrue": plugin_enabled,
            "composeIncrementalReused": bool(first_counts) and second_counts == [0] and plugin_enabled}


def ci_class_evidence(java_root):
    """Read actual five-module class bytes; logs alone do not certify Java17 output."""
    java_root = Path(java_root).resolve()
    modules, failures, gaps = {}, [], []
    for module in ("vlx-webview-core", "vlx-webview-swing", "vlx-webview-javafx", "vlx-webview-swt", "vlx-webview-compose"):
        root = java_root / module / "target/classes"
        classes = {}
        if any(parent.is_symlink() for parent in (root, root.parent, root.parent.parent)) or not root.resolve().is_relative_to(java_root):
            failures.append(module + ": class output is outside fixed module or uses a symlink")
            modules[module] = {"directory": str(root), "classCount": 0, "classes": classes}
            continue
        for path in sorted(root.rglob("*.class")):
            if not path.is_file():
                failures.append(module + ": class output is not a regular file: " + str(path.relative_to(root)))
                continue
            if path.is_symlink() or not path.resolve().is_relative_to(root.resolve()):
                failures.append(module + ": class is outside fixed output")
                continue
            data = path.read_bytes()
            major = int.from_bytes(data[6:8], "big") if len(data) >= 8 and data[:4] == b"\xca\xfe\xba\xbe" else None
            classes[str(path.relative_to(root))] = {"bytes": len(data), "sha256": hashlib.sha256(data).hexdigest(), "major": major}
            if major != 61:
                failures.append(module + ": invalid class or major is not61: " + str(path.relative_to(root)))
        if not classes:
            gaps.append(module + ": no generated classes observed")
        modules[module] = {"directory": str(root), "classCount": len(classes), "classes": classes}
    return {"status": "FAIL" if failures else "UNVERIFIED" if gaps else "PASS_JAVA17_CLASSES",
            "modules": modules, "failures": failures, "unverifiedReasons": gaps,
            "totalClasses": sum(item["classCount"] for item in modules.values()),
            "scope": "Generated class bytes at this observation; no source behavior or platform/UI claim"}


def ci(args, evidence):
    require_lease(args.lease_file, "local-maven-output")
    require_lease(args.lease_file, "global-acceptance")
    sources = sorted(path for base in (ROOT / "java", ROOT / "native/host/src", ROOT / "tools/quality")
                     for path in base.rglob("*") if path.is_file() and not any(part in ("target", "build", "__pycache__") for part in path.relative_to(ROOT).parts)
                     and path.suffix in (".java", ".kt", ".xml", ".h", ".cc", ".py", ".json"))
    source_before = {str(path.relative_to(ROOT)): digest(path) for path in sources}
    save(evidence.output / "ci-source-manifest.json", {"before": source_before})
    env = ci_child_environment()
    if Path(env["JAVA_HOME"]).resolve() != Path(args.java_home).resolve():
        raise ValueError("fixed JAVA_HOME does not match the requested Java17 directory")
    java, _ = java_paths(args.java_home)
    version = evidence.command("java-version", [str(java), "-version"], env=env)
    if version["exitCode"] or not re.search(r'version "17[.\"]', Path(version["log"]).read_text()):
        return 2
    pre = preflight()
    save(evidence.output / "preflight.json", pre)
    maven_version = evidence.command("maven-version", ["mvn", "-version"], timeout=30, env=env)
    maven_version_log = Path(maven_version["log"]).read_text()
    if maven_version["exitCode"] or not re.search(r"Java version:\s*17(?:[.,\s]|$)", maven_version_log):
        save(evidence.output / "result.json", {"status": "PARTIAL", "reason": "Maven's actual Java17 identity was not observed",
             "mavenVersion": maven_version, "stagesExecuted": 0})
        return 2
    command = ["mvn", "-B", "-T", "1"] + (["-o"] if args.offline else []) + ["-Dkotlin.compiler.incremental=true", "-f", "java/pom.xml", "compile"]
    first = evidence.command("four-ui-first", command, timeout=1800, env=env)
    first_classes = ci_class_evidence(ROOT / "java") if first["exitCode"] == 0 else None
    second = evidence.command("four-ui-second", [command[0], "-X", *command[1:]], timeout=1800, env=env) if first["exitCode"] == 0 else None
    second_classes = ci_class_evidence(ROOT / "java") if second and second["exitCode"] == 0 else None
    first_log = Path(first["log"]).read_text()
    second_log = Path(second["log"]).read_text() if second else ""
    maven_evidence = ci_maven_evidence(first_log, second_log)
    core_zero = {"status": "PASS" if maven_evidence["coreDependencyPassLines"] else "UNVERIFIED", "evidence": first["log"],
                 "module": "vlx-webview-core", "passLines": maven_evidence["coreDependencyPassLines"]}
    modules = ["vlx-webview-core", "vlx-webview-swing", "vlx-webview-javafx", "vlx-webview-swt", "vlx-webview-compose"]
    module_evidence = {module: bool(re.search(r"@ " + re.escape(module) + r"\b", first_log)) for module in modules}
    # Other owners supply exact entry points. No arbitrary shell or implicit native build is created here.
    spec = json.loads(Path(args.spec).read_text()) if args.spec else {}
    stages = ci_probes(args, evidence, env)
    for name in ("audit", "native", "nativeBoundaries", "sandbox", "semantics"):
        entry = spec.get(name)
        if name in ("sandbox", "semantics"):
            require_lease(args.lease_file, "global-acceptance")
        if name == "native" and entry:
            require_lease(args.lease_file, "local-native-output")
        stages[name] = ci_stage(name, entry, args, evidence, env)
    kotlin = {"status": "UNVERIFIED", "reason": "second-build incremental diagnostic not observed"}
    if second:
        explicit = next(check for check in pre["checks"] if check["name"] == "compose-explicit-incremental")
        if maven_evidence["composeIncrementalReused"] and explicit["status"] == "PASS":
            kotlin = {"status": "PASS", "evidence": second["log"], "module": "vlx-webview-compose",
                      "pluginReadIncrementalTrue": True, "firstCompiledCounts": maven_evidence["composeFirstCompiledCounts"],
                      "secondCompiledCounts": maven_evidence["composeSecondCompiledCounts"]}
    source_after = {str(path.relative_to(ROOT)): digest(path) if path.is_file() else None for path in sources}
    source_changes = [name for name in source_before if source_before[name] != source_after[name]]
    save(evidence.output / "ci-source-manifest.json", {"before": source_before, "after": source_after, "changed": source_changes})
    result = {"preflight": pre, "fourUiFirst": first, "fourUiSecond": second, "kotlinIncremental": kotlin, "coreZeroDependencies": core_zero, "moduleExecution": module_evidence,
              "mavenVersion": maven_version, "mavenEvidence": maven_evidence,
              "sourceChangesDuringRun": source_changes, "sourceManifest": str(evidence.output / "ci-source-manifest.json"),
              "java17ClassEvidence": {"first": first_classes, "second": second_classes},
              "stages": stages, "externalCi": "UNVERIFIED: this local runner does not establish external CI execution",
              "platform": platform.platform(), "otherPlatforms": "UNVERIFIED until separately executed"}
    all_pass = pre["failCount"] == 0 and first["exitCode"] == 0 and second and second["exitCode"] == 0 and core_zero["status"] == "PASS" and all(module_evidence.values()) and first_classes and second_classes and first_classes["status"] == second_classes["status"] == "PASS_JAVA17_CLASSES" and kotlin["status"] == "PASS" and all(r["status"] == "PASS" for r in stages.values())
    failed = bool(source_changes) or pre["failCount"] != 0 or first["exitCode"] not in (0, 2) or (second and second["exitCode"] not in (0, 2)) or any(stage["status"] == "FAIL" for stage in stages.values())
    failed = failed or any(item and item["status"] == "FAIL" for item in (first_classes, second_classes))
    result["status"] = "FAIL" if failed else "PASS_LOCAL" if all_pass else "PARTIAL"
    save(evidence.output / "result.json", result)
    return 1 if failed else 0 if all_pass else 2


def main():
    logging.basicConfig(level=logging.INFO, format="%(asctime)s [%(levelname)-5s] [system] %(message)s", datefmt="%Y-%m-%d %H:%M:%S")
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="action", required=True)
    for name in ("preflight", "protocol", "ci", "snapshot", "lifecycle", "compile-tools"):
        item = sub.add_parser(name)
        item.add_argument("--output", required=True, help="fresh directory below target/")
        if name in ("protocol", "ci", "lifecycle", "compile-tools"):
            item.add_argument("--java-home", required=True)
        if name == "protocol":
            item.add_argument("--diagnostics", action="store_true", help="also run the 3 read-only diagnostics scenarios")
        if name == "ci":
            item.add_argument("--lease-file", required=True)
            item.add_argument("--grant", help="global-acceptance grant message ID for the sandbox wrapper")
            item.add_argument("--spec")
            item.add_argument("--offline", action="store_true")
        if name == "snapshot":
            item.add_argument("--pid", type=int)
            item.add_argument("--samples", type=int, default=3)
            item.add_argument("--interval", type=float, default=1)
        if name == "lifecycle":
            item.add_argument("--phase-sampling", action="store_true", help="bound active/closed measurement fences in the existing fixture; no product channel")
            item.add_argument("--lease-file", required=True)
            item.add_argument("--host-manifest")
            item.add_argument("--runtime-directory", help="fresh absolute task-owned temporary directory; short enough for the production Unix socket path")
            item.add_argument("--resource-policy", help="preregistered resource bounds and matching baseline evidence")
            mode = item.add_mutually_exclusive_group()
            mode.add_argument("--prepare-only", action="store_true", help="snapshot sources only without compiling or executing")
            mode.add_argument("--prepared-source", action="store_true", help="consume an existing prepared source snapshot without re-reading the live working tree")
            item.add_argument("--duration", type=int, default=300)
            item.add_argument("--instances", type=int, default=2)
            item.add_argument("--warmup-cycles", type=int, default=10)
            item.add_argument("--steady-cycles", type=int, default=10)
    args = parser.parse_args()
    if args.action == "lifecycle" and args.prepared_source:
        output = Path(args.output).resolve()
        if (ROOT / "target").resolve() not in output.parents or (output / "commands.json").exists() or (output / "result.json").exists():
            raise ValueError("prepared lifecycle output must not have been compiled or executed")
        prepared_state = json.loads((output / "source-copy-ready.json").read_text())
        if prepared_state.get("state") != "COPIED_NOT_COMPILED_NOT_EXECUTED":
            raise ValueError("lifecycle source copy is not ready")
        evidence = Evidence.__new__(Evidence)
        evidence.output, evidence.commands = output, []
        save(output / "environment-execute.json", snapshot())
    else:
        evidence = Evidence(args.output)
    if args.action == "compile-tools":
        return compile_tools(args, evidence)
    if args.action == "preflight":
        result = preflight()
        save(evidence.output / "result.json", result)
        print(json.dumps(result, ensure_ascii=False, indent=2))
        return 1 if result["failCount"] else 0
    if args.action == "snapshot":
        if not 1 <= args.samples <= 60 or not 0 <= args.interval <= 30:
            raise ValueError("bounded sampling requires samples 1..60 and interval 0..30 seconds")
        for index in range(args.samples):
            save(evidence.output / f"snapshot-{index:03}.json", snapshot(args.pid))
            if index + 1 < args.samples:
                time.sleep(args.interval)
        return 0
    if args.action == "lifecycle":
        if not 1 <= args.duration <= 90000 or not 2 <= args.instances <= 4:
            raise ValueError("duration must be 1..90000 seconds, instances 2..4")
        if not 10 <= args.warmup_cycles <= 100 or not 10 <= args.steady_cycles <= 100:
            raise ValueError("warmup and steady windows each require 10..100 cycles")
        return lifecycle(args, evidence)
    return protocol(args, evidence) if args.action == "protocol" else ci(args, evidence)


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (ValueError, OSError, KeyError) as error:
        LOG.error("event=runner status=UNVERIFIED reason=%s", error, exc_info=True)
        sys.exit(2)
