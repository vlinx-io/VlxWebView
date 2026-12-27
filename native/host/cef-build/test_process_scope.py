"""Synthetic POSIX process-tree regression tests; does not compile or launch CEF or touch unrelated processes."""

import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import time
import unittest

import build
from process_scope import ProcessScope, process_rows


@unittest.skipIf(os.name == "nt", "Windows uses taskkill /PID /T and is verified separately on Windows")
class ProcessScopeTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.root = Path(self.directory.name)
        self.scopes = []
        self.parents = []

    def tearDown(self):
        errors = []
        marker = self.root / "timeout-child.json"
        try:
            if marker.exists():
                identity = json.loads(marker.read_text())
                current = process_rows().get(identity["pid"])
                if current and all(current[key] == identity[key] for key in ("birth", "exe")):
                    self.scopes.append(ProcessScope(identity["pid"]))
        except Exception as error:
            errors.append("Child process identity check failed: " + repr(error))
        for scope in self.scopes:
            try:
                remaining = scope.terminate(grace_seconds=0.2, kill_seconds=2)
                if remaining:
                    errors.append("Synthetic child processes did not all exit: " +
                                  ",".join(str(row["pid"]) for row in remaining))
            except Exception as error:
                errors.append("Process tree cleanup failed: " + repr(error))
        try:
            for parent in self.parents:
                try:
                    if parent.poll() is None:
                        parent.kill()
                    parent.wait(timeout=3)
                except Exception as error:
                    errors.append("Direct child process cleanup failed: " + repr(error))
        finally:
            try:
                self.directory.cleanup()
            except Exception as error:
                errors.append("Temporary directory cleanup failed: " + repr(error))
        self.assertEqual(errors, [], "\n".join(errors))

    def wait_until(self, condition, seconds=4):
        deadline = time.monotonic() + seconds
        while time.monotonic() < deadline:
            if condition():
                return
            time.sleep(0.05)
        self.fail("Synthetic process did not reach the expected state within bounded time")

    def spawn_tree(self):
        child = ("import os,json,signal,time,pathlib;"
                 "signal.signal(signal.SIGTERM,signal.SIG_IGN);"
                 "data=bytearray(12*1024*1024);"
                 "data[::4096]=b'x'*(len(data)//4096);"
                 "pathlib.Path(%r).write_text(json.dumps({'pid':os.getpid(),'pgid':os.getpgid(0)}));"
                 "time.sleep(30)") % str(self.root / "child.json")
        parent = ("import subprocess,sys,time,pathlib;"
                  "subprocess.Popen([sys.executable,'-c',%r],start_new_session=True);"
                  "\nwhile not pathlib.Path(%r).exists(): time.sleep(0.05)") % (
                      child, str(self.root / "parent-exit"))
        process = subprocess.Popen([sys.executable, "-c", parent], start_new_session=True)
        self.parents.append(process)
        scope = ProcessScope(process.pid)
        self.scopes.append(scope)
        self.wait_until(lambda: (scope.refresh() is not None and
                                (self.root / "child.json").exists()))
        child_id = json.loads((self.root / "child.json").read_text())
        self.wait_until(lambda: any(row["pid"] == child_id["pid"] for row in scope.refresh()))
        return process, scope, child_id

    def test_cross_group_rss_and_unrelated_process_survives(self):
        unrelated = subprocess.Popen([sys.executable, "-c", "import time;time.sleep(30)"],
                                     start_new_session=True)
        self.parents.append(unrelated)
        outsider = ProcessScope(unrelated.pid)
        self.scopes.append(outsider)
        parent, scope, child = self.spawn_tree()
        self.assertNotEqual(child["pgid"], os.getpgid(parent.pid))
        members = scope.refresh()
        self.assertNotIn(unrelated.pid, [row["pid"] for row in members])
        child_row = next(row for row in members if row["pid"] == child["pid"])
        self.assertGreaterEqual(child_row["rssBytes"], 8 * 1024 * 1024)
        self.assertGreaterEqual(scope.rss_bytes(), child_row["rssBytes"])
        self.assertEqual(scope.terminate(grace_seconds=0.2, kill_seconds=2), [])
        parent.wait(timeout=3)
        self.assertIsNone(unrelated.poll(), "Cleaning up target tree terminated an unrelated synthetic process")

    def test_observed_child_is_collected_after_parent_exits(self):
        parent, scope, child = self.spawn_tree()
        (self.root / "parent-exit").touch()
        parent.wait(timeout=3)
        members = scope.refresh()
        self.assertTrue(any(row["pid"] == child["pid"] for row in members))
        self.assertEqual(scope.terminate(grace_seconds=0.2, kill_seconds=2), [])

    def test_build_timeout_cleans_child_in_new_session(self):
        marker = self.root / "timeout-child.json"
        child = ("import os,json,signal,time,pathlib,subprocess;"
                 "signal.signal(signal.SIGTERM,signal.SIG_IGN);"
                 "env={**os.environ,'LC_ALL':'C'};"
                 "birth=subprocess.check_output(['ps','-p',str(os.getpid()),'-o','lstart='],text=True,env=env).strip();"
                 "exe=subprocess.check_output(['ps','-p',str(os.getpid()),'-o','comm='],text=True,env=env).strip();"
                 "pathlib.Path(%r).write_text(json.dumps({'pid':os.getpid(),'birth':birth,'exe':exe}));"
                 "time.sleep(30)") % str(marker)
        parent = ("import subprocess,sys,time;"
                  "subprocess.Popen([sys.executable,'-c',%r],start_new_session=True);"
                  "time.sleep(30)") % child
        with self.assertRaises(subprocess.TimeoutExpired):
            build.run([sys.executable, "-c", parent], timeout=1, quiet=True)
        self.assertTrue(marker.exists(), "Cross-group child process never started; cleanup was not exercised")
        child_pid = json.loads(marker.read_text())["pid"]
        row = process_rows().get(child_pid)
        self.assertTrue(row is None or row["state"].startswith("Z"),
                        "Cross-group child process is still running after command timeout")


if __name__ == "__main__":
    unittest.main()
