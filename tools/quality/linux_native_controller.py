#!/usr/bin/env python3
"""Deploy fixed inputs into an isolated Linux temporary directory, supervise the native probe, and collect complete evidence.

Runs only the entry point specified by the input manifest. Controller identity
records are kept separate from the five native boundary test results; short-lived
or detached descendants missed between polls remain UNVERIFIED. Does not modify
the underlying probe or identity helper.
"""
import argparse
import base64
import hashlib
import io
import json
import os
import select
import shlex
import signal
import subprocess
import sys
import tarfile
import time
from datetime import datetime, timezone
from pathlib import Path, PurePosixPath

sys.dont_write_bytecode = True
MARKER = "VLX_E_NATIVE_TRANSPORT_RESULT="
ENV_KEYS = ("HOME", "PATH", "LANG", "JAVA_HOME", "TMPDIR")
BOUNDARY = "Only observed identities; unsampled or immediately detached descendants remain UNVERIFIED."
CANCELLED = False


def utc():
    return datetime.now(timezone.utc).isoformat()


def sha(data):
    return hashlib.sha256(data).hexdigest()


def file_info(path):
    path = Path(path)
    if path.is_symlink() or not path.is_file():
        raise ValueError("expected a regular file: " + str(path))
    data = path.read_bytes()
    return {"sha256": sha(data), "bytes": len(data)}


def write_json(path, value):
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
    with path.open("x", encoding="utf-8") as stream:
        os.chmod(path, 0o600)
        json.dump(value, stream, ensure_ascii=False, indent=2)
        stream.write("\n")


def check_deadline(deadline, reserve=0):
    if CANCELLED or time.monotonic() + reserve >= deadline:
        raise TimeoutError("shared deadline or cancellation reached")


def cancelled(_signum, _frame):
    global CANCELLED
    CANCELLED = True


def install_signals():
    for name in ("SIGTERM", "SIGINT", "SIGHUP"):
        if hasattr(signal, name):
            signal.signal(getattr(signal, name), cancelled)


def archive_files(data, expected, deadline):
    """Verify the full whitelist and contents before allowing extraction into a fresh directory."""
    found = {}
    with tarfile.open(fileobj=io.BytesIO(data), mode="r:") as archive:
        for member in archive:
            check_deadline(deadline)
            name = member.name
            parts = PurePosixPath(name).parts
            if (not parts or name != str(PurePosixPath(name)) or
                    PurePosixPath(name).is_absolute() or ".." in parts or
                    not member.isfile() or name not in expected or name in found):
                raise ValueError("archive member is outside the regular-file whitelist")
            if member.size != expected[name]["bytes"]:
                raise ValueError("archive member size changed")
            stream = archive.extractfile(member)
            content = stream.read(member.size + 1)
            if {"sha256": sha(content), "bytes": len(content)} != expected[name]:
                raise ValueError("archive member content changed")
            found[name] = content
    if set(found) != set(expected):
        raise ValueError("archive file set changed")
    return found


def write_files(root, files, deadline):
    root = Path(root)
    for name, content in files.items():
        check_deadline(deadline)
        target = root / name
        target.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
        # root is exclusively created by this command; reject any symlink introduced along parent components.
        if any(parent.is_symlink() for parent in (target.parent, *target.parents)
               if parent == root or root in parent.parents):
            raise ValueError("archive parent became a symlink")
        descriptor = os.open(target, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600)
        with os.fdopen(descriptor, "wb") as stream:
            stream.write(content)


def verify_files(root, expected, deadline):
    result = {}
    for name in expected:
        check_deadline(deadline)
        result[name] = file_info(Path(root) / name)
    if result != expected:
        raise ValueError("fixed source hash or size changed")
    return result


def tool_identity(name, deadline):
    check_deadline(deadline)
    path = Path(name)
    before = path.stat()
    resolved = str(path.resolve(strict=True))
    data = path.read_bytes()
    after = path.stat()
    identity = {"resolved": resolved, "sha256": sha(data), "bytes": len(data),
                "device": before.st_dev, "inode": before.st_ino,
                "mode": before.st_mode, "mtimeSeconds": int(before.st_mtime)}
    if any(getattr(before, key) != getattr(after, key) for key in
           ("st_dev", "st_ino", "st_size", "st_mtime_ns", "st_mode")):
        raise ValueError("tool changed while reading")
    return identity


def verify_tools(expected, deadline):
    actual = {name: tool_identity(name, deadline) for name in expected}
    if actual != expected:
        raise ValueError("remote tool identity changed")
    return actual


def proc_identity(pid, boot_id):
    """Read Linux /proc identity for controller transport cleanup without modifying the ps helper."""
    directory = Path("/proc") / str(pid)
    try:
        text = (directory / "stat").read_text()
    except FileNotFoundError:
        return None
    fields = text[text.rfind(")") + 2:].split()
    if len(fields) < 22:
        raise ValueError("short proc stat")
    result = {"pid": int(pid), "bootId": boot_id, "startTicks": int(fields[19]),
              "ppid": int(fields[1]), "pgid": int(fields[2]), "state": fields[0],
              "rssBytes": int(fields[21]) * os.sysconf("SC_PAGE_SIZE"),
              "exe": None, "exeDevice": None, "exeInode": None}
    try:
        result["exe"] = os.readlink(directory / "exe")
        info = (directory / "exe").stat()
        result.update(exeDevice=info.st_dev, exeInode=info.st_ino)
    except FileNotFoundError:
        # Zombie processes have no exe link; incomplete live identities cannot be signaled.
        pass
    return result


def same_birth(left, right):
    return left and right and all(left[key] == right[key] for key in
                                  ("pid", "bootId", "startTicks"))


class LinuxScope:
    def __init__(self, root, boot_id):
        self.boot_id = boot_id
        self.root = root
        self.latest = {root["pid"]: root} if root else {}
        self.history = {}
        self.signal_calls = []
        self.errors = []
        self.zombies = []
        if root:
            self.remember(root)

    def remember(self, row):
        self.latest[row["pid"]] = dict(row)
        key = (row["pid"], row["startTicks"], row["exe"], row["exeInode"])
        self.history[key] = dict(row)

    def refresh(self, deadline):
        check_deadline(deadline)
        rows = {}
        for entry in Path("/proc").iterdir():
            check_deadline(deadline)
            if not entry.name.isdecimal():
                continue
            try:
                row = proc_identity(int(entry.name), self.boot_id)
            except (OSError, ValueError):
                if int(entry.name) in self.latest:
                    self.errors.append({"pid": int(entry.name), "status": "IDENTITY_UNREADABLE"})
                continue
            if row:
                rows[row["pid"]] = row
        owned = {pid for pid, old in self.latest.items()
                 if same_birth(old, rows.get(pid))}
        while True:
            added = {pid for pid, row in rows.items()
                     if row["ppid"] in owned and pid not in owned and pid not in self.latest}
            if not added:
                break
            owned.update(added)
        for pid in owned:
            self.remember(rows[pid])
        self.zombies = [rows[pid] for pid in sorted(owned) if rows[pid]["state"] == "Z"]
        return [rows[pid] for pid in sorted(owned) if rows[pid]["state"] != "Z"]

    def cleanup(self, deadline, reaper=None):
        remaining = []
        term_end = min(deadline, time.monotonic() + 2)
        for sig, phase_end in ((signal.SIGTERM, term_end), (signal.SIGKILL, deadline)):
            while time.monotonic() < phase_end:
                # Cleanup must not be interrupted again by the cancellation flag, while the deadline still applies.
                try:
                    if reaper:
                        reaper()
                    remaining = self.refresh_for_cleanup(phase_end)
                    if not remaining and not self.zombies:
                        return {"status": "OBSERVED_EXITED" if self.root and not self.errors else "UNVERIFIED",
                                "remainingObserved": [], "signalCalls": self.signal_calls,
                                "remainingZombies": [], "errors": self.errors, "boundary": BOUNDARY}
                    for row in sorted(remaining, key=lambda item: item["pid"] == self.root["pid"]):
                        if time.monotonic() >= phase_end:
                            break
                        current = proc_identity(row["pid"], self.boot_id)
                        if (same_birth(row, current) and current["state"] != "Z" and row["exe"] and
                                all(current[key] == row[key] for key in ("exe", "exeDevice", "exeInode"))):
                            try:
                                os.kill(row["pid"], sig)
                                self.signal_calls.append({"utc": utc(), "identity": current, "signal": int(sig)})
                            except ProcessLookupError:
                                pass
                except (OSError, ValueError, TimeoutError) as error:
                    self.errors.append({"type": type(error).__name__})
                    break
                time.sleep(min(0.05, max(0, phase_end - time.monotonic())))
        return {"status": "UNVERIFIED", "remainingObserved": remaining,
                "remainingZombies": self.zombies, "signalCalls": self.signal_calls,
                "errors": self.errors, "boundary": BOUNDARY}

    def refresh_for_cleanup(self, deadline):
        global CANCELLED
        previous = CANCELLED
        CANCELLED = False
        try:
            return self.refresh(deadline)
        finally:
            CANCELLED = previous


def remote_command(argv, name, base, env, deadline, maximum, boot_id, all_scopes):
    check_deadline(deadline, 5)
    record = {"argv": argv, "cwd": str(base), "startedUtc": utc(),
              "maximumSeconds": maximum, "environmentKeys": list(env)}
    clock = time.monotonic()
    end = min(deadline - 5, clock + maximum)
    scope = None
    process = None
    with (base / (name + ".stdout")).open("xb") as stdout, (base / (name + ".stderr")).open("xb") as stderr:
        try:
            process = subprocess.Popen(argv, cwd=base, stdin=subprocess.DEVNULL,
                                       stdout=stdout, stderr=stderr, env=env, start_new_session=True)
            root = proc_identity(process.pid, boot_id)
            record.update(pid=process.pid, rootIdentity=root)
            scope = LinuxScope(root, boot_id)
            all_scopes.append(scope)
            if root is None or root["exe"] is None:
                raise ValueError("command root identity was not observed")
            while process.poll() is None:
                check_deadline(end)
                scope.refresh(end)
                time.sleep(min(0.05, max(0, end - time.monotonic())))
            record["actualExitCode"] = process.returncode
        except (OSError, ValueError, TimeoutError) as error:
            record.update(error=type(error).__name__, actualExitCode=process.poll() if process else None)
        finally:
            if process:
                # Reap only this Popen root after exit; never wait on or match by process name.
                process.poll()
            if scope:
                record["cleanup"] = scope.cleanup(min(deadline, time.monotonic() + 5), process.poll)
                record["observedIdentities"] = list(scope.history.values())
            else:
                record["cleanup"] = {"status": "UNVERIFIED", "remainingObserved": [], "boundary": BOUNDARY}
            if process:
                record["actualExitCode"] = process.poll()
    record.update(endedUtc=utc(), durationSeconds=time.monotonic() - clock)
    record["exitCode"] = record.get("actualExitCode") if not record.get("error") else 2
    if record["cleanup"]["status"] != "OBSERVED_EXITED":
        record["exitCode"] = 2
    write_json(base / (name + ".json"), record)
    return record


def packed_evidence(root, deadline, maximum):
    files, total = {}, 0
    for path in sorted(root.rglob("*")):
        check_deadline(deadline)
        if path.is_symlink() or (not path.is_dir() and not path.is_file()):
            raise ValueError("unexpected evidence file type")
        if not path.is_file():
            continue
        name = path.relative_to(root).as_posix()
        files[name] = file_info(path)
        total += files[name]["bytes"]
        if total > maximum or len(files) > 512:
            raise ValueError("transport evidence exceeds the fixed bound")
    buffer = io.BytesIO()
    with tarfile.open(fileobj=buffer, mode="w") as archive:
        for name, info in files.items():
            check_deadline(deadline)
            data = (root / name).read_bytes()
            if file_info(root / name) != info:
                raise ValueError("evidence changed during packaging")
            member = tarfile.TarInfo(name)
            member.size, member.mode = len(data), 0o600
            archive.addfile(member, io.BytesIO(data))
    return {"files": files, "fileBytes": total, "archiveSHA256": sha(buffer.getvalue()),
            "archiveBase64": base64.b64encode(buffer.getvalue()).decode("ascii")}


def remote_deploy(payload):
    spec = payload["input"]
    clock = time.monotonic()
    deadline = clock + spec["budgetsSeconds"]["remoteTotal"]
    work_end = deadline - 20
    boot_id = Path("/proc/sys/kernel/random/boot_id").read_text().strip()
    root_identity = proc_identity(os.getpid(), boot_id)
    record = {"startedUtc": utc(), "rootIdentity": root_identity, "commands": [],
              "environmentKeys": list(spec["remoteEnvironment"]), "originalFiveCases": None,
              "boundary": BOUNDARY, "originalHelperBoundary": "ps comm and second-precision birth remain unchanged; no claim of full exe identity"}
    scopes = []
    base = Path(spec["remoteTaskBase"])
    created = False
    try:
        archive = base64.b64decode(payload["archiveBase64"], validate=True)
        if {"sha256": sha(archive), "bytes": len(archive)} != spec["archiveInfo"]:
            raise ValueError("fixed deployment archive changed")
        files = archive_files(archive, spec["files"], work_end)
        record["toolsBefore"] = verify_tools(spec["tools"], work_end)
        if os.uname().sysname != "Linux" or os.uname().machine != "x86_64":
            raise ValueError("remote platform changed")
        if base.parent.resolve(strict=True) != (Path.home() / "Temp").resolve() or os.path.lexists(base):
            raise ValueError("remote task parent or fresh path changed")
        base.mkdir(mode=0o700)
        created = True
        (base / "control").mkdir(mode=0o700)
        (base / "source").mkdir(mode=0o700)
        write_files(base / "source", files, work_end)
        write_json(base / "control/input.json", spec)
        write_json(base / "control/resource-leases-granted.json", payload["lease"])
        record["sourceBefore"] = verify_files(base / "source", spec["files"], work_end)
        for name in ("ld", "timeout"):
            command = remote_command(["/usr/bin/" + name, "--version"], name + "-version",
                                     base / "control", spec["remoteEnvironment"], work_end,
                                     5, boot_id, scopes)
            record["commands"].append(command)
            if command["exitCode"] != 0:
                raise ValueError("missing version query or cleanup failed")
        verify_tools(spec["tools"], work_end)
        command = remote_command(spec["nativeArgv"], "existing-native-wrapper", base / "control",
                                 spec["remoteEnvironment"], work_end,
                                 spec["budgetsSeconds"]["nativeWrapper"], boot_id, scopes)
        record["commands"].append(command)
        result = Path(spec["remoteOutput"]) / "result.json"
        if result.is_file():
            record["originalFiveCases"] = json.loads(result.read_text())
        record["exitCode"] = command["exitCode"]
    except (OSError, ValueError, KeyError, TimeoutError, tarfile.TarError) as error:
        record.update(exitCode=2, error=type(error).__name__, reason=str(error))
    finally:
        record["finalScopeChecks"] = [scope.cleanup(min(deadline - 10, time.monotonic() + 5)) for scope in scopes]
        if any(item["status"] != "OBSERVED_EXITED" for item in record["finalScopeChecks"]):
            record["exitCode"] = 2
        record["observedIdentities"] = [row for scope in scopes for row in scope.history.values()]
        if created:
            try:
                record["sourceAfter"] = verify_files(base / "source", spec["files"], deadline - 10)
                record["toolsAfter"] = verify_tools(spec["tools"], deadline - 10)
            except (OSError, ValueError, TimeoutError) as error:
                record.update(exitCode=2, postVerificationError=type(error).__name__)
        record.update(endedUtc=utc(), durationSeconds=time.monotonic() - clock)
        if created:
            write_json(base / "control/remote-result.json", record)
            try:
                record["artifactTransport"] = packed_evidence(base, deadline, spec["maximumEvidenceFileBytes"])
            except (OSError, ValueError, TimeoutError) as error:
                record.update(exitCode=2, artifactTransportError=type(error).__name__)
    return record


def remote_post(payload):
    """Second bounded transport pass verifying that the original agent root and observed descendants exited without running product code."""
    deadline = time.monotonic() + 10
    boot_id = Path("/proc/sys/kernel/random/boot_id").read_text().strip()
    rows = payload["identities"]
    scopes = []
    mismatched_boot = any(row["bootId"] != boot_id for row in rows)
    if mismatched_boot:
        return {"exitCode": 2, "status": "UNVERIFIED", "reason": "boot identity changed", "boundary": BOUNDARY}
    for row in rows:
        scopes.append(LinuxScope(row, boot_id))
    checks = [scope.cleanup(deadline) for scope in scopes]
    return {"exitCode": 0 if all(check["status"] == "OBSERVED_EXITED" for check in checks) else 2,
            "checks": checks, "observedIdentities": [row for scope in scopes for row in scope.history.values()],
            "endedUtc": utc(), "boundary": BOUNDARY}


def remote_main(payload):
    os.umask(0o077)
    install_signals()
    try:
        result = remote_deploy(payload) if payload["operation"] == "deploy" else remote_post(payload)
    except Exception as error:
        result = {"exitCode": 2, "error": type(error).__name__, "reason": str(error), "boundary": BOUNDARY}
    sys.stdout.write(MARKER + json.dumps(result, ensure_ascii=True, separators=(",", ":")) + "\n")
    sys.stdout.flush()
    raise SystemExit(result["exitCode"])


def local_transport(spec, payload, controller, name, output, deadline, maximum):
    from process_scope import ProcessScope
    check_deadline(deadline, 5)
    remote = ["/usr/bin/env", "-i"] + [key + "=" + spec["remoteEnvironment"][key] for key in ENV_KEYS]
    remote += ["/usr/bin/nice", "-n", "19", "/usr/bin/python3", "-", "--remote-agent"]
    argv = spec["sshPrefix"] + [shlex.join(remote)]
    content = controller + ("\nremote_main(json.loads(" + repr(json.dumps(payload, ensure_ascii=True)) + "))\n").encode()
    # stdin contains only task sources and control metadata; raw bytes are preserved in the isolated 0600 evidence directory.
    (output / (name + ".stdin.py")).write_bytes(content)
    os.chmod(output / (name + ".stdin.py"), 0o600)
    record = {"argv": argv, "cwd": str(output), "startedUtc": utc(), "environmentKeys": list(ENV_KEYS),
              "stdinSHA256": sha(content), "stdinBytes": len(content)}
    scope, process = None, None
    end = min(deadline - 5, time.monotonic() + maximum)
    env = {key: os.environ[key] for key in ENV_KEYS}
    with (output / (name + ".stdout")).open("xb") as stdout, (output / (name + ".stderr")).open("xb") as stderr:
        try:
            process = subprocess.Popen(argv, cwd=output, stdin=subprocess.PIPE, stdout=stdout,
                                       stderr=stderr, env=env, start_new_session=True)
            record["pid"] = process.pid
            scope = ProcessScope(process.pid, sample_timeout=min(1, max(0.001, end - time.monotonic())))
            if process.pid not in scope.observed:
                raise ValueError("local SSH root identity was not observed")
            os.set_blocking(process.stdin.fileno(), False)
            send_end = min(end, time.monotonic() + 15)
            offset = 0
            while offset < len(content):
                check_deadline(send_end)
                if process.poll() is not None:
                    raise ValueError("SSH ended before fixed input was sent")
                _, writable, _ = select.select([], [process.stdin], [], min(0.1, send_end - time.monotonic()))
                if writable:
                    try:
                        offset += os.write(process.stdin.fileno(), content[offset:offset + 65536])
                    except BlockingIOError:
                        pass
            process.stdin.close()
            record["stdinBytesSentToLocalSSH"] = offset
            while process.poll() is None:
                check_deadline(end)
                try:
                    process.wait(timeout=min(0.25, end - time.monotonic()))
                except subprocess.TimeoutExpired:
                    pass
                scope.refresh(sample_timeout=min(1, max(0.001, end - time.monotonic())))
            record["actualExitCode"] = process.returncode
        except (OSError, ValueError, TimeoutError, subprocess.SubprocessError) as error:
            record.update(exitCode=2, error=type(error).__name__)
        finally:
            remaining = scope.terminate(min(deadline, time.monotonic() + 5)) if scope else []
            record["localCleanup"] = {"status": "OBSERVED_EXITED" if scope and scope.cleanup_verified and
                                      process.poll() is not None else "UNVERIFIED",
                                      "remainingObserved": remaining,
                                      "observedIdentities": list(scope.identities.values()) if scope else [],
                                      "boundary": BOUNDARY}
            if process:
                record["actualExitCode"] = process.poll()
                if process.stdin:
                    process.stdin.close()
    record.setdefault("exitCode", record.get("actualExitCode"))
    if record["localCleanup"]["status"] != "OBSERVED_EXITED":
        record["exitCode"] = 2
    record["endedUtc"] = utc()
    write_json(output / (name + "-transport.json"), record)
    return record


def parse_transport(output, name, maximum):
    path = output / (name + ".stdout")
    if path.stat().st_size > maximum:
        raise ValueError("transport result exceeds fixed byte bound")
    lines = path.read_text().splitlines()
    matches = [line[len(MARKER):] for line in lines if line.startswith(MARKER)]
    if len(matches) != 1:
        raise ValueError("missing or duplicate remote result")
    return json.loads(matches[0])


def local_main():
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--input", required=True)
    parser.add_argument("--lease-file", required=True)
    parser.add_argument("--grant", required=True)
    parser.add_argument("--output", required=True)
    args = parser.parse_args()
    install_signals()
    spec = json.loads(Path(args.input).read_text())
    deadline = time.monotonic() + spec["budgetsSeconds"]["localTotal"]
    for key in ENV_KEYS:
        if key not in os.environ:
            raise ValueError("required outer environment key missing: " + key)
    if file_info(__file__) != spec["controllerInfo"] or file_info(Path(__file__).with_name("process_scope.py")) != spec["localHelperInfo"]:
        raise ValueError("controller or fixed local helper changed")
    archive = Path(spec["archive"]).read_bytes()
    if {"sha256": sha(archive), "bytes": len(archive)} != spec["archiveInfo"]:
        raise ValueError("fixed deployment archive changed")
    archive_files(archive, spec["files"], deadline)
    verify_files(spec["localNineFileRoot"], spec["files"], deadline)
    lease = json.loads(Path(args.lease_file).read_text())
    selected = {}
    for name in ("global-acceptance", "remote-linux-x64"):
        item = lease["resources"][name]
        if item.get("owner") != "E" or item.get("state") != "granted" or item.get("grantMessage") != args.grant:
            raise ValueError("explicit matching resource grant required")
        selected[name] = {key: item[key] for key in ("owner", "state", "grantMessage")}
    output = Path(args.output)
    if str(output) != spec["localOutput"] or output.is_symlink():
        raise ValueError("output does not match fixed input")
    output.mkdir(mode=0o700, parents=True, exist_ok=False)
    controller = Path(__file__).read_bytes()
    payload = {"operation": "deploy", "input": spec, "archiveBase64": base64.b64encode(archive).decode("ascii"),
               "lease": {"resources": selected, "sourceLeaseSHA256": sha(Path(args.lease_file).read_bytes())}}
    write_json(output / "prelaunch.json", {"utc": utc(), "inputInfo": file_info(args.input),
                                         "controllerInfo": file_info(__file__), "environmentKeys": list(ENV_KEYS),
                                         "resources": selected})
    record = {"startedUtc": utc(), "grantMessage": args.grant, "boundary": BOUNDARY, "exitCode": 2}
    remote_result = None
    artifacts = None
    try:
        transport = local_transport(spec, payload, controller, "deploy", output, deadline - 20,
                                    spec["budgetsSeconds"]["deployTransport"])
        record["deployTransport"] = transport
        remote_result = parse_transport(output, "deploy", spec["maximumTransportBytes"])
        artifacts = remote_result.pop("artifactTransport", None)
        record["remoteResult"] = remote_result
        if transport["localCleanup"]["status"] != "OBSERVED_EXITED":
            raise ValueError("previous transport cleanup unresolved; stop")
        rows = [remote_result["rootIdentity"]] + remote_result.get("observedIdentities", [])
        if any(row is None for row in rows):
            raise ValueError("remote root identity missing; no inferred cleanup")
        # Verify only the latest observed exe per PID; startTicks prevents matching reused PIDs.
        latest = {(row["pid"], row["bootId"], row["startTicks"]): row for row in rows}
        post = local_transport(spec, {"operation": "post", "identities": list(latest.values())},
                               controller, "post", output, deadline, 15)
        record["postTransport"] = post
        post_result = parse_transport(output, "post", spec["maximumTransportBytes"])
        record["remotePost"] = post_result
        # Collect the bounded post-check result before unpacking returned evidence so archive work does not consume cleanup budget.
        if artifacts:
            data = base64.b64decode(artifacts["archiveBase64"], validate=True)
            if sha(data) != artifacts["archiveSHA256"] or artifacts["fileBytes"] > spec["maximumEvidenceFileBytes"]:
                raise ValueError("returned evidence changed or exceeded bound")
            if len(artifacts["files"]) > 512 or sum(item["bytes"] for item in artifacts["files"].values()) != artifacts["fileBytes"]:
                raise ValueError("returned evidence manifest invalid")
            files = archive_files(data, artifacts["files"], deadline)
            (output / "remote-evidence").mkdir(mode=0o700)
            write_files(output / "remote-evidence", files, deadline)
            record["returnedEvidence"] = {key: artifacts[key] for key in ("files", "fileBytes", "archiveSHA256")}
        if (transport["exitCode"] == 0 and remote_result["exitCode"] == 0 and artifacts and
                post["exitCode"] == 0 and post_result["exitCode"] == 0):
            record["exitCode"] = 0
        else:
            record["exitCode"] = remote_result.get("exitCode", 2) or 2
    except (OSError, ValueError, KeyError, TimeoutError, tarfile.TarError) as error:
        record.update(exitCode=2, error=type(error).__name__, reason=str(error))
    finally:
        try:
            record["localSourceAfter"] = verify_files(spec["localNineFileRoot"], spec["files"], deadline)
        except (OSError, ValueError, TimeoutError) as error:
            record.update(exitCode=2, localPostVerificationError=type(error).__name__)
        record["endedUtc"] = utc()
        write_json(output / "controller-result.json", record)
    print("controller exitCode=" + str(record["exitCode"]) + " output=" + str(output), flush=True)
    return record["exitCode"]


if __name__ == "__main__" and "--remote-agent" not in sys.argv:
    try:
        raise SystemExit(local_main())
    except (OSError, ValueError, KeyError, TimeoutError) as error:
        print("controller status=UNVERIFIED error=" + type(error).__name__, file=sys.stderr)
        raise SystemExit(2)
