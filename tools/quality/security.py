#!/usr/bin/env python3
"""Engine evidence checks and a controlled integrity-guard drill; does not upgrade an engine."""
import argparse
import datetime as dt
import hashlib
import json
import logging
import re
import shutil
import urllib.request
from html.parser import HTMLParser
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SOURCE = "https://chromiumembedded.github.io/cef/branches_and_building.html"
LOG = logging.getLogger("vlxwebview.quality.security")


class Plain(HTMLParser):
    def __init__(self):
        super().__init__()
        self.parts = []
    def handle_data(self, data):
        self.parts.append(data)


def digest(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def output_directory(value):
    path = Path(value).resolve()
    if ROOT / "target" not in path.parents:
        raise ValueError("evidence must be in a new directory below repository target/")
    path.mkdir(parents=True, exist_ok=False)
    return path


def save(path, result):
    path.write_text(json.dumps(result, ensure_ascii=False, indent=2)+"\n", encoding="utf-8")


def supported_branches(raw):
    parser = Plain()
    parser.feed(raw.decode("utf-8"))
    text = " ".join(" ".join(parser.parts).split())
    # The navigation also contains these labels; anchor at the body occurrence immediately preceding the channel policy.
    current = text.find("Current Release Branches (Supported)", text.find("Version Number Format", text.find("Release Branches") + 1) + 1)
    policy = text.find("CEF is currently tracking", current)
    legacy = text.find("Legacy Release Branches (Unsupported)", policy)
    if policy < 0 or legacy < 0:
        raise ValueError("upstream document structure changed; support cannot be inferred")
    section = text[policy:legacy]
    matches = re.findall(r"\b(Beta|Stable|Extended|LTC|LTS)\s+(\d{4})\s+(\d{3})\s", section)
    if not matches:
        raise ValueError("supported release table not recognized")
    return [{"channel": channel, "branch": branch, "major": int(major)} for channel, branch, major in matches]


def capture(path):
    with urllib.request.urlopen(SOURCE, timeout=15) as response:
        raw = response.read(2 * 1024 * 1024 + 1)
    if len(raw) > 2 * 1024 * 1024:
        raise ValueError("upstream document exceeds bounded capture size")
    (path / "branches.html").write_bytes(raw)
    result = {"capturedUtc": dt.datetime.now(dt.timezone.utc).isoformat(), "url": SOURCE,
              "sha256": digest(path / "branches.html"), "supported": supported_branches(raw),
              "scope": "upstream table membership at capture time, not application compatibility or installed runtime evidence"}
    save(path / "support.json", result)
    return result


def lock_checks(lock_path):
    lock = json.loads(Path(lock_path).read_text())
    directory = Path(lock_path).parent / "patches"
    checks = []
    for patch in lock["patches"]:
        path = directory / patch["scope"] / patch["file"]
        checks.append({"file": str(path), "expected": patch["sha256"], "actual": digest(path) if path.is_file() else None,
                       "status": "PASS" if path.is_file() and digest(path) == patch["sha256"] else "FAIL"})
    return lock, checks


def drill(path, lock_path):
    lock, checks = lock_checks(lock_path)
    if any(check["status"] != "PASS" for check in checks):
        raise ValueError("lock integrity failed before the controlled drill")
    original = Path(checks[0]["file"])
    scratch = path / "temporary-patch-copy"
    shutil.copyfile(original, scratch)
    initial = digest(scratch)
    with scratch.open("ab") as stream:
        stream.write(b"\nquality integrity drill\n")
    bad = digest(scratch)
    detected = bad != checks[0]["expected"]
    shutil.copyfile(original, scratch)
    restored = digest(scratch)
    result = {"startedUtc": dt.datetime.now(dt.timezone.utc).isoformat(), "cefLockedVersion": lock["cef"]["version"],
              "sourceChecks": checks, "temporaryCopy": str(scratch), "originalSha256": initial,
              "tamperedSha256": bad, "restoredSha256": restored, "tamperRejected": detected,
              "originalUnchanged": digest(original) == initial, "restoredVerified": restored == initial,
              "status": "PASS_GUARD_ONLY" if detected and restored == initial and digest(original) == initial else "FAIL",
              "remaining": ["supported candidate selection/build", "actual patch migration", "profile migration and runtime rollback", "vulnerability response exercise on the candidate"]}
    save(path / "result.json", result)
    return result


def main():
    logging.basicConfig(level=logging.INFO,format="%(asctime)s [%(levelname)-5s] [system] %(message)s",datefmt="%Y-%m-%d %H:%M:%S")
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=("capture-support", "lock-check", "integrity-drill"))
    parser.add_argument("--output", required=True)
    parser.add_argument("--lock", default=str(ROOT / "native/host/cef-build/cef-lock.json"))
    args = parser.parse_args()
    path = output_directory(args.output)
    if args.action == "capture-support":
        result = capture(path)
    elif args.action == "integrity-drill":
        result = drill(path, args.lock)
    else:
        lock, checks = lock_checks(args.lock)
        result = {"cefLockedVersion": lock["cef"]["version"], "checks": checks, "status": "PASS_INTEGRITY_ONLY" if all(c["status"] == "PASS" for c in checks) else "FAIL"}
        save(path / "result.json", result)
    LOG.info("event=%s status=%s", args.action, result.get("status", "CAPTURED"))
    print(json.dumps(result, ensure_ascii=False, indent=2))
    return 1 if result.get("status") == "FAIL" else 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except (OSError, ValueError, KeyError) as error:
        LOG.error("event=security status=UNVERIFIED reason=%s", error, exc_info=True)
        raise SystemExit(2)
