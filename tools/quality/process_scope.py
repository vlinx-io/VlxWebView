"""Track POSIX descendant processes by observed identity; cleanup shares a single deadline.

Polling cannot observe descendants that detach from their parent between samples,
and ps start timestamps have one-second precision.
"""

import os
import signal
import subprocess
import time


def process_rows(timeout=1):
    env = {key: os.environ[key] for key in
           ("HOME", "PATH", "LANG", "JAVA_HOME", "TMPDIR") if key in os.environ}
    env["LC_ALL"] = "C"
    result = subprocess.run(
        ["ps", "-axo", "pid=,ppid=,pgid=,rss=,stat=,lstart=,comm="],
        capture_output=True, text=True, timeout=timeout, check=True, env=env)
    rows = {}
    for line in result.stdout.splitlines():
        fields = line.split(None, 10)
        if len(fields) != 11:
            continue
        pid, parent, group, rss = map(int, fields[:4])
        rows[pid] = {"pid": pid, "ppid": parent, "pgid": group,
                     "rssBytes": rss * 1024, "state": fields[4],
                     "birth": " ".join(fields[5:10]), "exe": fields[10]}
    return rows


class ProcessScope:
    """Accept only verified descendants of the root process; never infer ownership by process name or group."""

    def __init__(self, pid, sample_timeout=1):
        self.root_pid = pid
        self.observed = {}
        self.identities = {}
        self.cleanup_verified = False
        self.cleanup_error = None
        self.signal_attempts = []
        rows = process_rows(timeout=sample_timeout)
        if pid in rows:
            self._remember(rows[pid])
        self.refresh(rows)

    def _remember(self, row):
        self.observed[row["pid"]] = row
        key = (row["pid"], row["birth"], row["exe"])
        self.identities[key] = dict(row)

    def refresh(self, rows=None, sample_timeout=1):
        if rows is None:
            rows = process_rows(timeout=sample_timeout)
        owned = {pid for pid, old in self.observed.items()
                 if pid in rows and rows[pid]["birth"] == old["birth"]}
        while True:
            added = {pid for pid, row in rows.items()
                     if row["ppid"] in owned and pid not in self.observed}
            if not added:
                break
            for pid in added:
                self._remember(rows[pid])
            owned.update(added)
        for pid in owned:
            self._remember(rows[pid])
        return [rows[pid] for pid in sorted(owned)
                if not rows[pid]["state"].startswith("Z")]

    def terminate(self, deadline, grace_seconds=2):
        """Verify birth/exe before signaling; sampling, SIGTERM, and SIGKILL share the caller's total deadline."""
        self.cleanup_verified = False
        self.cleanup_error = None
        members = [row for row in self.observed.values()
                   if not row["state"].startswith("Z")]
        term_deadline = min(deadline, time.monotonic() + grace_seconds)
        for sig, phase_deadline in ((signal.SIGTERM, term_deadline),
                                    (signal.SIGKILL, deadline)):
            while time.monotonic() < phase_deadline:
                try:
                    remaining = phase_deadline - time.monotonic()
                    if remaining <= 0:
                        break
                    rows = process_rows(timeout=min(1, remaining))
                    members = self.refresh(rows)
                    if not members:
                        self.cleanup_verified = self.root_pid in self.observed
                        return []
                    members.sort(key=lambda row: row["pid"] == self.root_pid)
                    for row in members:
                        remaining = phase_deadline - time.monotonic()
                        if remaining <= 0:
                            break
                        current = process_rows(timeout=min(1, remaining)).get(row["pid"])
                        if time.monotonic() >= phase_deadline:
                            break
                        if current and not current["state"].startswith("Z") and all(
                                current[key] == row[key] for key in ("birth", "exe")):
                            try:
                                os.kill(row["pid"], sig)
                                self.signal_attempts.append({"pid": row["pid"], "birth": row["birth"],
                                                             "exe": row["exe"], "signal": sig.name,
                                                             "delivered": True})
                            except ProcessLookupError:
                                self.signal_attempts.append({"pid": row["pid"], "birth": row["birth"],
                                                             "exe": row["exe"], "signal": sig.name,
                                                             "delivered": False, "reason": "ProcessLookupError"})
                            except OSError as error:
                                self.signal_attempts.append({"pid": row["pid"], "birth": row["birth"],
                                                             "exe": row["exe"], "signal": sig.name,
                                                             "delivered": False, "reason": type(error).__name__})
                                raise
                except (OSError, subprocess.SubprocessError) as error:
                    self.cleanup_error = type(error).__name__
                    return members
                time.sleep(min(0.05, max(0, phase_deadline - time.monotonic())))
        # Remain unverified without a final empty snapshot; delivering signals does not prove process exit.
        return members
