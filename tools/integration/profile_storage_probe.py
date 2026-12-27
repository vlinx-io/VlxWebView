"""Read-only probe for synthetic profile storage files; reports categories and counts without exposing database values or credentials."""
from pathlib import Path
import json
import sqlite3
import shutil
import tempfile
import sys


def inspect(root):
    counts = {"cookieRows": 0, "loginRows": 0, "formRows": 0,
              "localStorageMarkers": 0, "extensionManifests": 0,
              "modifiedPreferences": 0}
    files = []
    errors = []
    for path in sorted(root.rglob("*")):
        if not path.is_file():
            continue
        name = path.name
        if name in {"Cookies", "Login Data", "Web Data", "Preferences"}:
            files.append({"category": name, "bytes": path.stat().st_size})
        try:
            if name in {"Cookies", "Login Data", "Web Data"}:
                # Chromium may hold exclusive locks on SQLite databases; inspect only temporary file copies without touching live databases.
                with tempfile.TemporaryDirectory(prefix="vlx-disk-probe-") as temporary:
                    copied = Path(temporary) / path.name
                    shutil.copy2(path, copied)
                    wal = path.with_name(path.name + "-wal")
                    if wal.exists():
                        shutil.copy2(wal, copied.with_name(copied.name + "-wal"))
                    connection = sqlite3.connect(copied.as_uri() + "?mode=ro", uri=True, timeout=0.1)
                    try:
                        inspect_database(connection, name, counts)
                    finally:
                        connection.close()
            elif "Local Storage" in path.parts:
                data = path.read_bytes()
                marker = "vlx-restart-check"
                if marker.encode() in data or marker.encode("utf-16-le") in data:
                    counts["localStorageMarkers"] += 1
            elif name == "manifest.json" and "Extensions" in path.parts:
                if json.loads(path.read_text()).get("name") == "Vlx synthetic restart":
                    counts["extensionManifests"] += 1
            elif name == "Preferences":
                preferences = json.loads(path.read_text())
                desired = [("settings.a11y.caretbrowsing.enabled", True),
                           ("net.network_prediction_options", 2),
                           ("autofill.enabled", False)]
                for dotted, expected in desired:
                    value = preferences
                    for key in dotted.split("."):
                        value = value.get(key) if isinstance(value, dict) else None
                    if value == expected and type(value) is type(expected):
                        counts["modifiedPreferences"] += 1
        except Exception as error:
            errors.append({"category": name, "errorType": type(error).__name__})
    return {"counts": counts, "files": files, "errors": errors,
            "databaseRead": "file copy not synchronized with live database transactions; zero count does not prove long-term non-persistence"}


def inspect_database(connection, name, counts):
    tables = [row[0] for row in connection.execute(
        "SELECT name FROM sqlite_master WHERE type='table'")]
    if name == "Cookies" and "cookies" in tables:
        counts["cookieRows"] += connection.execute(
            "SELECT count(*) FROM cookies WHERE name IN (?, ?)",
            ("persistent-check", "session-check")).fetchone()[0]
    elif name == "Login Data" and "logins" in tables:
        counts["loginRows"] += connection.execute(
            "SELECT count(*) FROM logins WHERE username_value = ?",
            ("synthetic-user",)).fetchone()[0]
    elif name == "Web Data":
        for table in tables:
            quoted_table = '"' + table.replace('"', '""') + '"'
            columns = [row[1] for row in connection.execute(
                "PRAGMA table_info(" + quoted_table + ")")]
            if not columns:
                continue
            predicates = ["CAST(\"" + column.replace('"', '""')
                          + "\" AS TEXT) LIKE ?" for column in columns]
            counts["formRows"] += connection.execute(
                "SELECT count(*) FROM " + quoted_table + " WHERE "
                + " OR ".join(predicates),
                tuple("%Synthetic%" for _ in columns)).fetchone()[0]

if __name__ == "__main__":
    root = Path(sys.argv[1]).resolve(strict=True)
    print(json.dumps(inspect(root), sort_keys=True))
