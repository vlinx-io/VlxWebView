"""Task-local active/closed measurement fences; no Browser or host protocol."""
import datetime as dt
import hashlib
import time
import uuid
from pathlib import Path


def properties(path):
    path = Path(path)
    if path.is_symlink() or not path.is_file():
        raise ValueError("measurement marker must be a regular task file")
    values = {}
    for line in path.read_text().splitlines():
        if not line or line.startswith("#"):
            continue
        key, separator, value = line.partition("=")
        if not separator or key in values:
            raise ValueError("damaged measurement marker")
        values[key] = value
    return values


def write_properties(path, values):
    path = Path(path)
    if path.exists() or path.is_symlink():
        raise ValueError("measurement marker already exists")
    text = "".join(f"{key}={value}\n" for key, value in values.items())
    temporary = path.with_name(path.name + ".writing")
    with temporary.open("x") as stream:
        stream.write(text)
    # Readers never see a partially written acknowledgement. link() does not
    # replace an existing marker, even if another writer races this check.
    import os
    os.link(temporary, path)
    temporary.unlink()


class PhaseSampler:
    def __init__(self, output, duration, interval=30):
        self.output = Path(output).resolve()
        self.directory = self.output / "measurement-phases"
        self.duration, self.interval = duration, interval
        self.nonce = uuid.uuid4().hex
        self.pending = None
        self.completed, self.errors = [], []
        self.sequence, self.snapshot_index = 0, 0

    def begin(self, clock, timeout):
        self.deadline = clock + timeout
        self.next_tick = clock + self.interval
        self.last_tick = clock + self.duration
        self.directory.mkdir(mode=0o700, exist_ok=False)
        write_properties(self.directory / "control.properties", {
            "nonce": self.nonce,
            "deadlineUtcMillis": int(dt.datetime.now(dt.timezone.utc).timestamp() * 1000 + timeout * 1000),
            "holdMillis": 5000,
        })

    def tick(self, root_pid, snapshot, save):
        now = time.monotonic()
        if self.errors:
            return
        if self.pending is None:
            # Half-open requested run: 30,60,... < duration; never request a
            # new active phase after the last complete workload cycle begins.
            if now < self.next_tick or self.next_tick >= self.last_tick:
                return
            self.sequence += 1
            directory = self.directory / f"sample-{self.sequence:06}"
            directory.mkdir(mode=0o700, exist_ok=False)
            self.pending = {"sequence": self.sequence, "directory": directory,
                            "phase": "active-after-gc", "cycle": None,
                            "deadline": min(self.deadline, now + self.interval),
                            "samples": [], "requestedUtc": dt.datetime.now(dt.timezone.utc).isoformat()}
            request = self.directory / "request.properties"
            temporary = self.directory / f"request-{self.sequence:06}.properties"
            write_properties(temporary, {"nonce": self.nonce, "sequence": self.sequence})
            temporary.replace(request)
            self.next_tick += self.interval
        pending = self.pending
        ready = pending["directory"] / (pending["phase"] + ".ready")
        if now >= pending["deadline"]:
            self.fail("phase marker missed bounded sampling deadline")
            return
        if not ready.exists():
            return
        try:
            marker = properties(ready)
            required = {"nonce", "sequence", "phase", "cycle", "pid", "hostPids", "terminals", "readyUtc"}
            if (set(marker) != required or marker["nonce"] != self.nonce
                    or marker["sequence"] != str(pending["sequence"])
                    or marker["phase"] != pending["phase"] or marker["pid"] != str(root_pid)
                    or not marker["cycle"].isdigit()
                    or (pending["cycle"] is not None and marker["cycle"] != pending["cycle"])):
                raise ValueError("measurement marker identity/phase/cycle mismatch")
            pending["cycle"] = marker["cycle"]
            host_pids = [int(pid) for pid in marker["hostPids"].split(",") if pid]
            if pending["phase"] == "active-after-gc":
                if len(host_pids) < 2 or len(set(host_pids)) != len(host_pids):
                    raise ValueError("active marker lacks the required two distinct hosts")
                pending["hosts"] = host_pids
            elif host_pids:
                raise ValueError("closed marker still lists an active host")
            sample_deadline = min(self.deadline, pending["deadline"], time.monotonic() + 4)
            value = snapshot(root_pid, deadline=sample_deadline)
            value["measurementPhase"] = {**marker, "readyPath": str(ready),
                "readySha256": hashlib.sha256(ready.read_bytes()).hexdigest(),
                "requestedUtc": pending["requestedUtc"], "sampleFinishedUtc": dt.datetime.now(dt.timezone.utc).isoformat()}
            target = self.output / "resources" / f"{self.snapshot_index:06}.json"
            save(target, value)
            pending["samples"].append({"path": str(target), "sha256": hashlib.sha256(target.read_bytes()).hexdigest(),
                                        "phase": marker["phase"], "cycle": int(marker["cycle"])})
            self.snapshot_index += 1
            if time.monotonic() >= sample_deadline:
                raise ValueError("stable phase snapshot exceeded its fixed budget; raw sample retained")
            rows = value.get("processTree", {}).get("processes", [])
            tree = value.get("processTree", {})
            if (tree.get("status") != "OBSERVED" or not rows
                    or root_pid not in {row["pid"] for row in rows}
                    or tree.get("queryRemainingObserved")
                    or any(row.get("metricIdentity", {}).get("status") != "MATCHED"
                           or any(type(row.get(key)) is not int or row[key] < 0
                                  for key in ("rssKiB", "fdCount", "threadCount")) for row in rows)):
                raise ValueError("phase measurement/identity is incomplete; raw sample retained without acknowledgement")
            if pending["phase"] == "active-after-gc":
                pending["activeRows"] = rows
                if not set(host_pids) <= {row["pid"] for row in rows}:
                    raise ValueError("active hosts are absent from the measured process inventory")
            else:
                terminal_rows = {}
                for row in marker["terminals"].split(","):
                    fields = row.split("|")
                    if (len(fields) != 3 or not fields[0].isdigit() or fields[2] != "false"
                            or fields[1] == "UNOBSERVED" or int(fields[0]) in terminal_rows):
                        raise ValueError("closed marker lacks confirmed handle/start identities")
                    birth = dt.datetime.fromisoformat(fields[1]).astimezone()
                    terminal_rows[int(fields[0])] = f"{birth:%a %b} {birth.day} {birth:%H:%M:%S %Y}"
                for row in pending["activeRows"]:
                    if row["pid"] != root_pid and terminal_rows.get(row["pid"]) != row["started"]:
                        raise ValueError("active descendant lacks the matching closed handle/start witness")
                if any(row["pid"] != root_pid for row in rows):
                    raise ValueError("closed process inventory still contains an owned descendant")
            write_properties(pending["directory"] / (pending["phase"] + ".ack"), {
                "nonce": self.nonce, "sequence": pending["sequence"], "phase": pending["phase"]})
            if pending["phase"] == "active-after-gc":
                pending["phase"] = "closed-after-gc"
                pending["deadline"] = min(self.deadline, time.monotonic() + self.interval)
            else:
                self.completed.append({"sequence": pending["sequence"], "cycle": int(marker["cycle"]),
                                       "samples": pending["samples"]})
                self.pending = None
        except (OSError, ValueError, KeyError, TypeError) as error:
            self.fail(str(error))

    def fail(self, reason):
        self.errors.append({"utc": dt.datetime.now(dt.timezone.utc).isoformat(), "reason": reason,
                            "sequence": self.pending["sequence"] if self.pending else None})
        if self.pending:
            cancel = self.pending["directory"] / "cancel"
            if not cancel.exists():
                write_properties(cancel, {"nonce": self.nonce, "sequence": self.pending["sequence"]})

    def finish(self):
        expected = (self.duration - 1) // self.interval
        if self.pending:
            self.fail("command ended with an unfinished active/closed sample pair")
        if len(self.completed) != expected:
            self.errors.append({"reason": "missing scheduled 30-second phase pairs", "expected": expected,
                                "actual": len(self.completed)})
        return {"status": "COMPLETE" if not self.errors else "UNVERIFIED", "intervalSeconds": self.interval,
                "expectedPairs": expected, "completedPairs": self.completed, "errors": self.errors,
                "boundary": "Only task fixture transitions fenced; autonomous CEF exits or unknown identities still remain gaps."}
