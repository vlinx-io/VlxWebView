"""Bind lifecycle execution to the actual Java17 classpath bytes, without a JVM."""
import hashlib
import json
from pathlib import Path


def inventory(directory):
    root = Path(directory)
    files, failures = {}, []
    if root.is_symlink() or not root.is_dir():
        return {"status": "FAIL", "files": {}, "classCount": 0,
                "fingerprint": None, "failures": ["class output is absent or a symlink"]}
    for path in sorted(root.rglob("*")):
        name = path.relative_to(root).as_posix()
        if path.is_symlink():
            failures.append("class output uses a symlink: " + name)
            continue
        if path.is_dir():
            continue
        if not path.is_file():
            failures.append("class output is not a regular file: " + name)
            continue
        before = path.stat()
        data = path.read_bytes()
        after = path.stat()
        if ((before.st_dev, before.st_ino, before.st_size, before.st_mtime_ns)
                != (after.st_dev, after.st_ino, after.st_size, after.st_mtime_ns)
                or len(data) != after.st_size):
            failures.append("class output changed while reading: " + name)
        item = {"bytes": len(data), "sha256": hashlib.sha256(data).hexdigest()}
        if path.suffix == ".class":
            major = int.from_bytes(data[6:8], "big") if len(data) >= 8 and data[:4] == b"\xca\xfe\xba\xbe" else None
            item["major"] = major
            if major != 61:
                failures.append("invalid class or major is not61: " + name)
        files[name] = item
    count = sum(name.endswith(".class") for name in files)
    if not count:
        failures.append("no generated classes observed")
    canonical = json.dumps(files, sort_keys=True, separators=(",", ":")).encode("utf-8")
    return {"status": "FAIL" if failures else "PASS_JAVA17_CLASSES", "files": files,
            "classCount": count, "fingerprint": hashlib.sha256(canonical).hexdigest(),
            "failures": failures}


def binding(value):
    if value.get("status") != "PASS_JAVA17_CLASSES" or value.get("failures"):
        raise ValueError("actual lifecycle classes are not confirmed Java17 output")
    return {"sha256": value["fingerprint"], "classCount": value["classCount"], "major": 61}


def verify_saved(directory, expected):
    """Recheck original class evidence and current bytes when accepting a baseline."""
    root = Path(directory)
    errors = []
    try:
        before = json.loads((root / "lifecycle-classes-before.json").read_text())
        after = json.loads((root / "lifecycle-classes-after.json").read_text())
        if binding(before) != expected or before != after:
            errors.append("compiled lifecycle class identity changed or differs from binding")
        actual = inventory(root / "build/classes")
        if actual != before:
            errors.append("compiled lifecycle class bytes differ from the original evidence")
    except (OSError, ValueError, TypeError, KeyError) as error:
        errors.append("compiled lifecycle class evidence missing or invalid: " + str(error))
    return errors
