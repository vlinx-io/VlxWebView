"""Track POSIX child processes for a command, preserving process identity and descendants across process groups."""

import os
import signal
import subprocess
import time


def process_rows(timeout=5):
    result = subprocess.run(
        ["ps", "-axo", "pid=,ppid=,pgid=,rss=,stat=,lstart=,comm="],
        capture_output=True, text=True, timeout=timeout, check=True,
        env={**os.environ, "LC_ALL": "C"})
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
    """Admit only verified descendants of a confirmed root process, never inferring ownership by name or shared process group.

    Once observed, descendants remain tracked by PID and birth timestamp even if they change process group, executable, or parent.
    Polling cannot prove ownership of daemons that immediately double-fork and detach before first observation.
    """

    def __init__(self, pid, sample_timeout=5):
        self.root_pid = pid
        self.observed = {}
        self.identities = {}
        rows = process_rows(timeout=sample_timeout)
        if pid in rows:
            self._remember(rows[pid])
        self.refresh(rows)

    def _remember(self, row):
        self.observed[row["pid"]] = row
        key = (row["pid"], row["birth"], row["exe"])
        self.identities[key] = dict(row)

    def refresh(self, rows=None, sample_timeout=5):
        if rows is None:
            rows = process_rows(timeout=sample_timeout)
        # Birth time must match so a recycled PID and its children are never adopted.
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

    def rss_bytes(self):
        return sum(row["rssBytes"] for row in self.refresh())

    def terminate(self, grace_seconds=2, kill_seconds=3):
        """Bounded cleanup of verified process identities; still collects observed descendants after the parent exits first."""
        # If a final snapshot cannot be obtained before the deadline, conservatively return the last observed members.
        members = [row for row in self.observed.values()
                   if not row["state"].startswith("Z")]
        for sig, seconds in ((signal.SIGTERM, grace_seconds),
                             (signal.SIGKILL, kill_seconds)):
            deadline = time.monotonic() + seconds
            while time.monotonic() < deadline:
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    break
                try:
                    rows = process_rows(timeout=min(1, remaining))
                except subprocess.TimeoutExpired:
                    break
                members = self.refresh(rows)
                if not members:
                    return []
                # Signal descendants before the root, re-verifying birth time and executable before every signal.
                members.sort(key=lambda row: row["pid"] == self.root_pid)
                for row in members:
                    remaining = deadline - time.monotonic()
                    if remaining <= 0:
                        break
                    try:
                        current = process_rows(timeout=min(1, remaining)).get(row["pid"])
                    except subprocess.TimeoutExpired:
                        break
                    if time.monotonic() >= deadline:
                        break
                    if current and all(current[key] == row[key]
                                       for key in ("birth", "exe")):
                        try:
                            os.kill(row["pid"], sig)
                        except ProcessLookupError:
                            pass
                if time.monotonic() >= deadline:
                    break
                time.sleep(min(0.05, max(0, deadline - time.monotonic())))
        return members
