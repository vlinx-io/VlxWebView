"""Bounded process metrics; disappearing identities remain measurement gaps."""
import datetime as dt
import re
import time
from pathlib import Path


def _records(text, inventory):
    records, errors = {}, []
    for line in text.splitlines():
        fields = line.split(None, 9 if inventory else 7)
        try:
            if inventory and len(fields) == 10:
                pid, ppid, rss = map(int, fields[:3])
                record = {"pid": pid, "ppid": ppid, "rssKiB": rss, "state": fields[3],
                          "started": " ".join(fields[4:9]), "executable": fields[9]}
            elif not inventory and len(fields) == 8:
                pid = int(fields[0])
                record = {"pid": pid, "state": fields[1],
                          "started": " ".join(fields[2:7]), "executable": fields[7]}
            else:
                raise ValueError("unexpected identity columns")
            if pid <= 0 or pid in records:
                raise ValueError("invalid or duplicate identity")
            records[pid] = record
        except ValueError as error:
            errors.append(str(error))
    return records, errors


def collect(root_pid, system, observe, budget_seconds=5):
    """Four Darwin queries per tree, never three queries per individual PID.

    RSS is the initial inventory observation; FD/threads are subsequent reads,
    not an atomic snapshot. A gap is never replaced with zero or filtered out.
    Only selected descendant IDs and executable names are retained (no argv).
    """
    if system not in ("Darwin", "Linux"):
        return {"status": "UNVERIFIED", "reason": "Windows requires an approved handle-count adapter"}
    started = time.monotonic()
    deadline = started + budget_seconds
    observations = []

    def query(kind, command):
        begin = time.monotonic()
        wall = dt.datetime.now(dt.timezone.utc).isoformat()
        if begin >= deadline:
            value = {"command": command, "exitCode": None, "unavailable": "SAMPLE_DEADLINE"}
        else:
            value = observe(command, timeout=min(1, deadline - begin))
        value = {**value, "kind": kind, "startedUtc": wall,
                 "endedUtc": dt.datetime.now(dt.timezone.utc).isoformat(),
                 "durationSeconds": time.monotonic() - begin}
        observations.append(value)
        return value

    inventory = query("inventory", ["ps", "-axo", "pid=,ppid=,rss=,state=,lstart=,comm="])
    all_records, parse_errors = _records(inventory.get("stdout", ""), True)
    if inventory.get("exitCode") != 0 or parse_errors or root_pid not in all_records:
        inventory.pop("stdout", None)  # Do not retain unrelated process inventory.
        return {"status": "UNVERIFIED", "rootPid": root_pid,
                "reason": "root or process inventory identity unavailable",
                "parseErrors": parse_errors, "metricObservations": observations}
    selected = {root_pid}
    while True:
        children = {pid for pid, row in all_records.items() if row["ppid"] in selected
                    and pid != inventory.get("pid")}
        if children <= selected:
            break
        selected |= children
    records = [all_records[pid] for pid in sorted(selected)]
    # The retained output is explicitly the selected subset of the original query.
    inventory["stdout"] = "\n".join(line for line in inventory["stdout"].splitlines()
                                    if line.split() and int(line.split()[0]) in selected)
    inventory["stdoutScope"] = "selected descendant identities only"
    pid_set = ",".join(str(pid) for pid in sorted(selected))
    fd_counts, thread_counts, fd_errors, thread_errors = {}, {}, {}, {}
    if system == "Darwin":
        fd = query("fd", ["lsof", "-nP", "-a", "-p", pid_set, "-Fpf"])
        counts, current = {}, None
        for line in fd.get("stdout", "").splitlines():
            if re.fullmatch(r"p\d+", line):
                current = int(line[1:])
                counts.setdefault(current, set())
            elif current in selected and re.fullmatch(r"f\d+", line):
                counts[current].add(int(line[1:]))
        # A failed/partial command never makes an incomplete count admissible.
        for pid in selected:
            fd_counts[pid] = len(counts[pid]) if fd.get("exitCode") == 0 and not fd.get("stderr") and pid in counts else None
            if fd_counts[pid] is None:
                fd_errors[pid] = {"observation": "fd", "exitCode": fd.get("exitCode"),
                                  "unavailable": fd.get("unavailable"), "pidSetPresent": pid in counts,
                                  "rawCandidateCount": len(counts[pid]) if pid in counts else None,
                                  "admissible": False,
                                  "reason": "nonzero batch search/error or missing PID; candidate output is not a successful complete metric"}
        threads = query("threads", ["ps", "-M", "-p", pid_set, "-o", "pid="])
        parsed_threads = {}
        malformed = False
        header = ["USER", "PID", "TT", "%CPU", "STAT", "PRI", "STIME", "UTIME", "COMMAND"]
        mode, current_group, full_groups = None, None, set()

        def valid_thread_values(cpu, state, priority, system_time, user_time):
            return (re.fullmatch(r"\d+(?:\.\d+)?", cpu)
                    and re.fullmatch(r"[A-Za-z<>+]+", state)
                    and re.fullmatch(r"\d+T?", priority)
                    and all(re.fullmatch(r"\d+(?::\d+)+(?:\.\d+)?", value)
                            for value in (system_time, user_time)))

        for line in threads.get("stdout", "").splitlines():
            fields = line.split()
            if not fields:
                continue
            if fields == header and mode is None:
                mode = "darwin-columns"
                continue
            if len(fields) == 1 and fields[0].isdigit() and mode in (None, "pid-only"):
                mode = "pid-only"
                pid = int(fields[0])
            elif (mode == "darwin-columns" and len(fields) >= 10
                  and fields[1].isdigit() and fields[1] == fields[-1]
                  and valid_thread_values(*fields[3:8])):
                # -M retains its header/default columns and appends -o pid=.
                # Every group starts with USER/TT/COMMAND and agreeing PID columns.
                pid = int(fields[1])
                if pid in full_groups:
                    malformed = True
                full_groups.add(pid)
                current_group = pid
            elif (mode == "darwin-columns" and len(fields) == 7
                  and fields[0].isdigit() and fields[0] == fields[-1]
                  and int(fields[0]) == current_group
                  and valid_thread_values(*fields[1:6])):
                # Mach continuation rows suppress USER, TT and COMMAND.
                # They must belong to the immediately preceding full PID group.
                pid = int(fields[0])
            else:
                malformed = True
                current_group = None
                continue
            if pid not in selected:
                malformed = True
                current_group = None
            parsed_threads[pid] = parsed_threads.get(pid, 0) + 1
        for pid in selected:
            thread_counts[pid] = parsed_threads.get(pid) if threads.get("exitCode") == 0 and not threads.get("stderr") and not malformed else None
            if thread_counts[pid] is None:
                thread_errors[pid] = {"observation": "threads", "exitCode": threads.get("exitCode"),
                                      "unavailable": threads.get("unavailable"), "pidSetPresent": pid in parsed_threads}
    else:
        begin = time.monotonic()
        for pid in sorted(selected):
            for name, directory, values, errors in (("fdCount", "fd", fd_counts, fd_errors),
                                                     ("threadCount", "task", thread_counts, thread_errors)):
                try:
                    if time.monotonic() >= deadline:
                        raise TimeoutError("sample deadline")
                    values[pid] = len(list(Path(f"/proc/{pid}/{directory}").iterdir()))
                except OSError as error:
                    values[pid] = None
                    errors[pid] = {"observation": "proc", "error": type(error).__name__, "errno": error.errno}
        observations.append({"kind": "proc", "durationSeconds": time.monotonic() - begin})
    identity = query("identity-after", ["ps", "-p", pid_set, "-o", "pid=,state=,lstart=,comm="])
    after_records, after_errors = _records(identity.get("stdout", ""), False)
    if identity.get("exitCode") == 1 and identity.get("stdout", "").strip():
        after_errors.append("failed identity query returned partial rows")
    for record in records:
        pid = record["pid"]
        record["fdCount"], record["threadCount"] = fd_counts.get(pid), thread_counts.get(pid)
        record["metricErrors"] = {key: error for key, error in
                                  (("fdCount", fd_errors.get(pid)), ("threadCount", thread_errors.get(pid))) if error}
        after = after_records.get(pid)
        matched = after is not None and all(after[key] == record[key] for key in ("pid", "started", "executable"))
        status, classification = "UNVERIFIED", "IDENTITY_QUERY_FAILED"
        if not after_errors and identity.get("exitCode") in (0, 1):
            if after is None:
                # Absence is an observation, not proof of cause or exact exit time.
                status, classification = "ABSENT_AT_RECHECK", "ABSENT_DURING_SAMPLE_EXIT_TIME_UNCONFIRMED"
                if "Z" in record["state"]:
                    status, classification = "EXITED_AT_INVENTORY", "EXITED_ZOMBIE_OBSERVED_AT_INVENTORY"
            elif after["pid"] == pid and after["started"] == record["started"] and "Z" in after["state"]:
                status, classification = "EXITED_AT_RECHECK", "EXITED_ZOMBIE_OBSERVED"
            elif matched:
                status = "MATCHED"
                classification = "MEASURED_MATCHED" if record["fdCount"] is not None and record["threadCount"] is not None else "LIVE_IDENTITY_MATCHED_METRIC_ACQUISITION_FAILED"
            else:
                status, classification = "CHANGED", "IDENTITY_CHANGED_OR_UNVERIFIED"
        record["metricIdentity"] = {"status": status, "exitCode": identity.get("exitCode"),
                                    "classification": classification, "after": after,
                                    "parseErrors": after_errors}
        record["rawMetricValues"] = {"fdCount": record["fdCount"], "threadCount": record["threadCount"]}
        if status != "MATCHED":
            record["fdCount"] = record["threadCount"] = None
    return {"status": "OBSERVED", "rootPid": root_pid, "processes": records,
            "totalRssKiB": sum(record["rssKiB"] for record in records),
            "missingMetrics": [f"{row['pid']}:{name}" for row in records for name in ("fdCount", "threadCount") if row[name] is None],
            "metricObservations": observations, "sampleDurationSeconds": time.monotonic() - started,
            "sampleBudgetSeconds": budget_seconds,
            "boundary": "Non-atomic sequential observations; ps birth has second precision and comm may change. Missing/absent/changed identities remain gaps; no unsampled/detached tree guarantee."}
