#!/usr/bin/env python3
"""Seven-target custom CEF build tool: check, sync, patch, incremental build, verify, and atomic install."""

import argparse
import contextlib
import ctypes
import datetime
import hashlib
import json
import os
import pathlib
import platform
import re
import signal
import shutil
import subprocess
import sys
import tempfile
import time
import urllib.request

from distribution import DEFAULT_LOCK, MANIFEST, activate, digest_file, inspect, read_lock, require_space, validate_layout, write_manifest
from process_scope import ProcessScope

HERE = pathlib.Path(__file__).resolve().parent
HOST = HERE.parent
GIB = 1024**3


def say(message, level="INFO"):
    print("%s [%-5s] [system] %s" % (datetime.datetime.now().strftime("%Y-%m-%d %H:%M:%S"), level, message), flush=True)


# Timeout for a single process-tree sample (ps). Under heavy load ps may take a few seconds; a slow sample is not a command timeout.
SAMPLE_TIMEOUT = 10


def run(command, cwd=None, env=None, timeout=86400, quiet=False, low_priority=False, resource_guard=None):
    command = [str(part) for part in command]
    say("command=" + subprocess.list2cmdline(command))
    options = {}
    if low_priority:
        if os.name == "nt":
            options["creationflags"] = subprocess.BELOW_NORMAL_PRIORITY_CLASS
        else:
            command = ["nice", "-n", "19"] + command
    if os.name == "nt":
        options["creationflags"] = options.get("creationflags", 0) | subprocess.CREATE_NEW_PROCESS_GROUP
    else:
        options["start_new_session"] = True
    deadline = time.monotonic() + timeout
    process = subprocess.Popen(command, cwd=cwd, env=env,
                               stdout=subprocess.PIPE if quiet else None, text=True, **options)
    say("command_pid=%d" % process.pid)
    scope = None
    try:
        if os.name != "nt":
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                raise subprocess.TimeoutExpired(command, timeout)
            scope = ProcessScope(process.pid, sample_timeout=min(SAMPLE_TIMEOUT, remaining))
        next_guard = time.monotonic()
        while True:
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                raise subprocess.TimeoutExpired(command, timeout)
            if scope:
                try:
                    scope.refresh(sample_timeout=min(SAMPLE_TIMEOUT, remaining))
                except subprocess.TimeoutExpired:
                    # A single slow ps sample under heavy load is not a command timeout; retry next tick and enforce only the overall deadline.
                    say("process_sample_slow=1", "WARN")
            if resource_guard and time.monotonic() >= next_guard:
                resource_guard()
                next_guard = time.monotonic() + 30
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                raise subprocess.TimeoutExpired(command, timeout)
            try:
                # Ninja subcommands may create separate process groups; continuously track PPID descendants rather than checking only on timeout.
                interval = (min(0.1, remaining) if scope else
                            min(30, remaining) if resource_guard else remaining)
                stdout, _ = process.communicate(timeout=interval)
                break
            except subprocess.TimeoutExpired:
                if time.monotonic() >= deadline:
                    raise
        if scope:
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                raise subprocess.TimeoutExpired(command, timeout)
            if scope.refresh(sample_timeout=min(SAMPLE_TIMEOUT, remaining)):
                raise RuntimeError("Command exited, but observed child processes from this invocation are still running")
    except BaseException as error:
        # Log the original error first so any cleanup timeout does not mask the root cause.
        say("command_error=" + repr(error), "ERROR")
        # Terminate only the verified PID tree spawned by this invocation; never match other builds by process name.
        if os.name == "nt":
            cleanup = subprocess.run(["taskkill", "/PID", str(process.pid), "/T", "/F"], timeout=15)
            say("cleanup_pid=%d exit_code=%d" % (process.pid, cleanup.returncode))
        else:
            if scope:
                # Command timed out or failed; terminate descendants promptly so child processes do not keep running.
                remaining = scope.terminate(grace_seconds=0.1, kill_seconds=3)
                if remaining:
                    say("cleanup_remaining_pids=" + ",".join(str(row["pid"]) for row in remaining), "ERROR")
            elif process.poll() is None:
                # If identity sampling failed, terminate only the direct Popen child without guessing other PIDs.
                process.terminate()
                try:
                    process.wait(timeout=2)
                except subprocess.TimeoutExpired:
                    process.kill()
        try:
            process.communicate(timeout=15)
        except subprocess.TimeoutExpired:
            process.kill()
            say("cleanup_wait_timeout pid=%d" % process.pid, "ERROR")
        raise
    if process.returncode:
        raise RuntimeError("Command failed, pid=%d exit_code=%d" % (process.pid, process.returncode))
    return stdout.strip() if quiet else None


def native_target(lock):
    system, machine = platform.system().lower(), platform.machine().lower()
    cpu = {"arm64": "arm64", "aarch64": "arm64", "amd64": "x64", "x86_64": "x64", "x86": "x86", "i686": "x86"}.get(machine)
    for name, target in lock["targets"].items():
        if target["system"] == system and target["target_cpu"] == cpu:
            return name
    raise ValueError("Unable to identify build host %s/%s; please specify --target explicitly" % (system, machine))


def physical_memory():
    if sys.platform == "darwin":
        return int(subprocess.check_output(["sysctl", "-n", "hw.memsize"], text=True))
    if sys.platform == "win32":
        class MemoryStatus(ctypes.Structure):
            _fields_ = [("length", ctypes.c_ulong), ("load", ctypes.c_ulong)] + [(name, ctypes.c_ulonglong) for name in ("total", "available", "total_page", "available_page", "total_virtual", "available_virtual", "extended")]
        status = MemoryStatus()
        status.length = ctypes.sizeof(status)
        if not ctypes.windll.kernel32.GlobalMemoryStatusEx(ctypes.byref(status)):
            raise OSError("Failed to read Windows physical memory information")
        return status.total
    return os.sysconf("SC_PHYS_PAGES") * os.sysconf("SC_PAGE_SIZE")



def installed_windows_sdk(folder_version):
    """WindowsSDKVersion set by vcvars is the Include folder name (e.g. 10.0.26100.0), shared across servicing updates of the same base SDK.
    When the first three components match, query the installed programs registry for the actual servicing version (e.g. 7705 in 10.1.26100.7705)."""
    parts = tuple(map(int, folder_version.split(".")))
    if os.name != "nt" or len(parts) != 4 or parts[3] != 0:
        return parts
    import winreg
    best = parts
    for root in (r"SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall", r"SOFTWARE\WOW6432Node\Microsoft\Windows\CurrentVersion\Uninstall"):
        try:
            key = winreg.OpenKey(winreg.HKEY_LOCAL_MACHINE, root)
        except OSError:
            continue
        with key:
            for index in range(winreg.QueryInfoKey(key)[0]):
                try:
                    with winreg.OpenKey(key, winreg.EnumKey(key, index)) as entry:
                        name = winreg.QueryValueEx(entry, "DisplayName")[0]
                        version = winreg.QueryValueEx(entry, "DisplayVersion")[0]
                except OSError:
                    continue
                match = re.match(r"Windows Software Development Kit - Windows (\d+\.\d+\.(\d+))\.(\d+)$", str(name))
                if match and int(match.group(2)) == parts[2]:
                    best = max(best, (parts[0], parts[1], parts[2], int(match.group(3))))
    return best

class Build:
    def __init__(self, options):
        self.options = options
        self.action_is_finish = getattr(options, "action", "") == "finish-sync"
        self.lock = read_lock(options.lock)
        if self.lock.get("package_only"):
            raise ValueError("Lock file is marked package_only and cannot be synced or built from source; use fetch_cef.py or standalone CMake linking")
        self.target = options.target or os.environ.get("VLX_CEF_TARGET") or native_target(self.lock)
        if self.target not in self.lock["targets"]:
            raise ValueError("Unknown target " + self.target)
        self.spec = self.lock["targets"][self.target]
        self.root = pathlib.Path(options.build_root or os.environ.get("VLX_CEF_BUILD_DIR") or pathlib.Path.home() / "Temp/vlxbrowser-cef-build").expanduser().resolve()
        self.chromium_git = self.root / "chromium_git"
        self.src = self.chromium_git / "chromium/src"
        self.cef = self.src / "cef"
        self.depot = self.root / "depot_tools"
        self.automate = self.root / "automate/automate-git.py"
        self.config = self.spec["config_dir"]
        self.output = self.src / "out" / self.config
        self.distrib = self.cef / "binary_distrib" / ("cef_binary_%s_%s" % (self.lock["cef"]["version"], self.target))
        self.jobs = int(options.jobs or os.environ.get("VLX_CEF_BUILD_JOBS") or self.lock["build"]["jobs"])
        # Default max concurrency is 2 on developer workstations; dedicated builders can raise VLX_CEF_MAX_JOBS while still passing --jobs explicitly.
        max_jobs = int(os.environ.get("VLX_CEF_MAX_JOBS", "2"))
        if not 1 <= self.jobs <= max_jobs:
            raise ValueError("CEF build parallelism (jobs) must be between 1 and %d (VLX_CEF_MAX_JOBS); cannot use all CPUs automatically" % max_jobs)
        self.flags = {"x64": ["--x64-build"], "arm64": ["--arm64-build"], "x86": []}[self.spec["target_cpu"]]
        self.env = os.environ.copy()
        self.env["PATH"] = str(self.depot) + os.pathsep + self.env["PATH"]
        self.env.pop("GOROOT", None)
        self.env.pop("GOPATH", None)
        # Allow appending host-specific GN arguments beyond locked gn_defines (e.g., setting mac_sdk_path when the host Xcode SDK
        # is newer than Chromium's bundled linker supports). Appends without overriding locked flags and records them in logs.
        self.extra_gn_defines = os.environ.get("VLX_CEF_EXTRA_GN_DEFINES", "").strip()
        gn_defines = self.lock["gn_defines"] + (" " + self.extra_gn_defines if self.extra_gn_defines else "")
        if self.extra_gn_defines:
            say("extra_gn_defines=" + self.extra_gn_defines)
        self.env.update(DEPOT_TOOLS_UPDATE="0", GN_DEFINES=gn_defines, GN_OUT_CONFIGS=self.config,
                        CEF_ARCHIVE_FORMAT=self.lock["build"]["archive_format"], CEF_ENABLE_AMD64="1", CEF_ENABLE_ARM64="1")
        if sys.platform == "win32":
            self.env["DEPOT_TOOLS_WIN_TOOLCHAIN"] = "0"

    def execute(self, command, cwd=None, quiet=False, low_priority=False, guard=False):
        return run(command, cwd, self.env, self.options.timeout, quiet, low_priority,
                   self.disk_guard if guard else None)

    def disk_guard(self):
        ancestor = self.root
        while not ancestor.exists():
            ancestor = ancestor.parent
        floor = int(os.environ.get("VLX_CEF_DISK_FLOOR_GB", "40"))
        if floor < 1:
            raise ValueError("Disk space floor must be a positive integer")
        if shutil.disk_usage(ancestor).free < floor * GIB:
            raise RuntimeError("Available disk space dropped below %d GiB during build; stopping task process tree and preserving incremental output" % floor)

    def describe(self):
        return {"target": self.target, "spec": self.spec, "version": self.lock["cef"]["version"],
                "build_root": str(self.root), "source": str(self.src), "output": str(self.output),
                "distribution": str(self.distrib), "jobs": self.jobs, "gn_defines": self.lock["gn_defines"],
                "extra_gn_defines": self.extra_gn_defines,
                "gn_out_configs": self.config, "architecture_flags": self.flags,
                "build_host_system": platform.system().lower(), "requires_host_system": self.spec["system"],
                "ninja_targets": self.ninja_targets(), "runtime_verified": False}

    def ninja_targets(self):
        targets = [self.lock["build"]["ninja_target"]]
        if self.spec["system"] == "linux":
            # With Chromium's bundled sysroot, CEF disables GTK (cef_use_gtk = !use_sysroot), so cefclient fails without gtk/gtk.h;
            # cefsimple does not use GTK while still building libcef.so and resources at the output root expected by make_distrib.py.
            targets = ["cefsimple"]
        if self.spec["system"] == "windows":
            # make_distrib.py requires both bootstrap.exe (GUI) and bootstrapc.exe (console).
            targets += ["bootstrap", "bootstrapc"]
        elif self.spec["system"] == "linux":
            targets.append("chrome_sandbox")
        return targets

    def resources(self, fresh=False, compile_work=False):
        ancestor = self.root
        while not ancestor.exists():
            ancestor = ancestor.parent
        free = shutil.disk_usage(ancestor).free
        total = physical_memory()
        load = os.getloadavg()[0] if hasattr(os, "getloadavg") else None
        snapshot = {"free_gib": round(free / GIB, 2), "ram_gib": round(total / GIB, 2),
                    "load1": load, "cpus": os.cpu_count(), "jobs": self.jobs, "fresh": fresh}
        say("resources=" + json.dumps(snapshot))
        floor = int(os.environ.get("VLX_CEF_DISK_FLOOR_GB", "40"))
        if floor < 1:
            raise ValueError("Disk space floor must be a positive integer")
        # Conservative entry requirement for a fresh full build; a macOS arm64 Release build uses ~52 GiB in practice, so
        # space-constrained machines can lower VLX_CEF_FRESH_DISK_GB while VLX_CEF_DISK_FLOOR_GB guards against disk exhaustion.
        fresh_required = int(os.environ.get("VLX_CEF_FRESH_DISK_GB", "150"))
        required = max(floor, fresh_required if fresh else floor)
        if free < required * GIB:
            raise RuntimeError("Insufficient free disk space (< %d GiB); free up capacity first -- existing sources or outputs are never deleted automatically" % required)
        if total < 16 * GIB:
            raise RuntimeError("Insufficient physical memory (< 16 GiB); full CEF builds require at least 16 GiB RAM without modifying system swap")
        if compile_work and load is not None and load > (os.cpu_count() or 1) * 1.5:
            raise RuntimeError("System load is too high (high load); retry after load recovers without stopping other tasks")
        return snapshot

    def host_guard(self):
        if platform.system().lower() != self.spec["system"]:
            raise RuntimeError("Cross-OS builds are not supported: target %s requires a %s build host; downloading a binary package does not imply local build/runtime capability" % (self.target, self.spec["system"]))

    def check(self):
        self.host_guard()
        self.resources(fresh=not self.src.exists())
        for name in ("git", "python3" if os.name != "nt" else "python", "ninja"):
            if not shutil.which(name):
                raise RuntimeError("Missing required build tool: " + name)
        if self.spec["system"] == "darwin":
            for command, minimum in ((["xcrun", "--show-sdk-version"], (26, 0)), (["sw_vers", "-productVersion"], (15, 6))):
                version = self.execute(command, quiet=True)
                parts = tuple(map(int, re.match(r"\d+(?:\.\d+)*", version)[0].split(".")))
                if parts < minimum:
                    raise RuntimeError("Toolchain or OS version is older than required by the locked branch: " + version)
        elif self.spec["system"] == "windows":
            if not shutil.which("cl") or not os.environ.get("WindowsSdkDir"):
                raise RuntimeError("Launch from a matching VS2022 17.13.4+ developer environment with the required Windows SDK installed")
            sdk = os.environ.get("WindowsSDKVersion", "").rstrip("\\/")
            required = self.lock.get("requirements", {}).get("windows_sdk", "10.0.26100.7705")
            if not sdk or installed_windows_sdk(sdk) < tuple(map(int, required.split("."))):
                raise RuntimeError("Windows SDK does not satisfy lock file requirement: " + required)
        elif self.spec["system"] == "linux":
            if not shutil.which("clang"):
                raise RuntimeError("Missing Linux build compiler clang; install dependencies per CEF documentation without automatic sudo")
        if not self.options.offline:
            for url in (self.lock["cef"]["url"], "https://cef-builds.spotifycdn.com/index.json", "https://chromium.googlesource.com/chromium/src/"):
                with urllib.request.urlopen(url, timeout=20) as response:
                    say("network_status=%s url=%s" % (response.status, url))
        self.verify_patches()

    def verify_patches(self):
        expected = set()
        for patch in self.lock["patches"]:
            if patch["scope"] not in ("cef", "chromium") or pathlib.PurePath(patch["file"]).name != patch["file"]:
                raise ValueError("Invalid patch scope or file path")
            path = HERE / "patches" / patch["scope"] / patch["file"]
            if digest_file(path) != patch["sha256"]:
                raise ValueError("Patch SHA-256 does not match lock file: " + str(path))
            expected.add(path.resolve())
        actual = set(path.resolve() for path in (HERE / "patches").glob("*/*.patch"))
        if actual != expected:
            raise ValueError("Patch directory contents do not match lock file patch set")
        say("patch_hashes_verified=%d" % len(expected))

    def verify_sources(self):
        cef_head = self.execute(["git", "-C", self.cef, "rev-parse", "HEAD"], quiet=True)
        if cef_head != self.lock["cef"]["commit"]:
            raise RuntimeError("CEF source HEAD does not match lock file")
        self.execute(["git", "-C", self.src, "merge-base", "--is-ancestor", self.lock["chromium"]["commit"], "HEAD"])
        depot_head = self.execute(["git", "-C", self.depot, "rev-parse", "HEAD"], quiet=True)
        if depot_head != self.lock["depot_tools"]["commit"]:
            raise RuntimeError("depot_tools HEAD does not match lock file")

    def patch_state(self, patch, reverse=False):
        root = self.cef if patch["scope"] == "cef" else self.src
        command = ["git", "-C", str(root), "apply", "--check"]
        if reverse:
            command.append("--reverse")
        return subprocess.run(command + [str(HERE / "patches" / patch["scope"] / patch["file"])], stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, timeout=30)

    def sync(self):
        self.check()
        # automate-git.py overwrites the CEF tree; refuse to sync when uncommitted modifications or patches exist.
        for root in (self.src, self.cef, self.chromium_git / "cef"):
            if (root / ".git").exists():
                status = self.execute(["git", "-C", root, "status", "--porcelain"], quiet=True)
                if status:
                    raise RuntimeError("Source tree has uncommitted modifications; preserve patches first and use an isolated build directory: " + str(root))
        self.root.mkdir(parents=True, exist_ok=True)
        if not self.depot.exists():
            self.execute(["git", "clone", self.lock["depot_tools"]["url"], self.depot])
        if self.execute(["git", "-C", self.depot, "status", "--porcelain"], quiet=True):
            raise RuntimeError("depot_tools has local modifications; refusing to overwrite")
        self.execute(["git", "-C", self.depot, "fetch", "origin", self.lock["depot_tools"]["commit"]])
        self.execute(["git", "-C", self.depot, "checkout", self.lock["depot_tools"]["commit"]])
        self.bootstrap_depot_tools()
        self.automate.parent.mkdir(parents=True, exist_ok=True)
        url = "https://raw.githubusercontent.com/chromiumembedded/cef/%s/tools/automate/automate-git.py" % self.lock["automate_git"]["commit"]
        data = urllib.request.urlopen(url, timeout=60).read()
        if hashlib.sha256(data).hexdigest() != self.lock["automate_git"]["sha256"]:
            raise RuntimeError("automate-git.py SHA-256 mismatch")
        self.automate.write_bytes(data)
        self.execute([sys.executable, self.automate, "--download-dir=" + str(self.chromium_git), "--depot-tools-dir=" + str(self.depot),
                      "--url=" + self.lock["cef"]["url"], "--branch=" + self.lock["cef"]["branch"], "--checkout=" + self.lock["cef"]["commit"],
                      "--chromium-checkout=" + self.lock["chromium"]["checkout"], "--no-chromium-history", "--with-pgo-profiles", "--no-build", "--no-distrib"] + self.flags, low_priority=True, guard=True)
        self.finish_sync()

    def bootstrap_depot_tools(self):
        # With DEPOT_TOOLS_UPDATE=0, update_depot_tools returns immediately without bootstrapping
        # (leaving Windows without git.bat/python3.bat for gclient and Unix without python3_bin_reldir.txt for gn gen).
        # Run bootstrap explicitly without updating the depot_tools checkout.
        if os.name == "nt":
            self.execute(["cmd", "/c", str(self.depot / "bootstrap" / "win_tools.bat")], self.depot)
        else:
            self.execute([str(self.depot / "ensure_bootstrap")], self.depot)

    def finish_sync(self):
        """Finalize source sync: generate build projects, commit a baseline after CEF's upstream patches, and verify commits.

        Also available as the standalone finish-sync action: if automate-git.py fetched sources and applied CEF patches
        but project generation failed, uncommitted CEF patches remain in the tree and block re-running sync; finish-sync
        runs only this finalization phase."""
        if not self.src.exists() or not self.cef.exists():
            raise RuntimeError("Source tree has not been synced yet; run sync first")
        if self.action_is_finish:
            self.bootstrap_depot_tools()
        self.generate()
        # Commit a baseline in the isolated Chromium checkout after CEF's built-in patches apply; never touches the VlxWebView Git repo.
        if self.execute(["git", "-C", self.src, "status", "--porcelain"], quiet=True):
            self.execute(["git", "-C", self.src, "add", "-u"])
            self.execute(["git", "-C", self.src, "commit", "-m", "Baseline after CEF upstream patches for VlxWebView custom patch diffs"])
        self.verify_sources()

    def generate(self):
        self.host_guard()
        script = self.cef / ("cef_create_projects.bat" if os.name == "nt" else "cef_create_projects.sh")
        command = ["cmd", "/c", str(script)] if os.name == "nt" else ["bash", script]
        self.execute(command, self.cef, low_priority=True)

    def patch(self):
        self.verify_patches()
        self.verify_sources()
        pending = []
        for patch in self.lock["patches"]:
            if self.patch_state(patch, reverse=True).returncode == 0:
                say("patch_already_applied=%s/%s" % (patch["scope"], patch["file"]))
            elif self.patch_state(patch).returncode == 0:
                pending.append(patch)
            else:
                raise RuntimeError("Patch cannot be applied cleanly and is not already applied: %s/%s" % (patch["scope"], patch["file"]))
        for patch in pending:
            root = self.cef if patch["scope"] == "cef" else self.src
            self.execute(["git", "-C", root, "apply", HERE / "patches" / patch["scope"] / patch["file"]])
        # Regenerate C API bindings and experimental API hashes whenever public headers change.
        self.execute([sys.executable, "tools/translator.py", "--root-dir", str(self.cef)], self.cef, low_priority=True)
        self.execute([sys.executable, "tools/version_manager.py", "-u", "--fast-check"], self.cef, low_priority=True)
        say("patches_applied=%d already_applied=%d" % (len(pending), len(self.lock["patches"]) - len(pending)))

    def verify_config(self):
        args = {}
        for line in (self.output / "args.gn").read_text(encoding="utf-8").splitlines():
            match = re.match(r"^(\w+)\s*=\s*(.+)$", line.split("#", 1)[0].strip())
            if match:
                args[match[1]] = match[2].strip()
        expected = {"is_debug": "false", "target_cpu": '"%s"' % self.spec["target_cpu"]}
        for item in self.lock["gn_defines"].split():
            key, value = item.split("=", 1)
            expected[key] = value
        for key, value in expected.items():
            if args.get(key) != value:
                raise RuntimeError("args.gn mismatch: %s expected %s, got %s" % (key, value, args.get(key)))
        if "target_os" in args and args["target_os"] != '"%s"' % self.spec["target_os"]:
            raise RuntimeError("args.gn target_os does not match target platform")
        say("gn_config_verified=" + json.dumps(expected))

    def build(self):
        self.host_guard()
        self.verify_patches()
        self.verify_sources()
        for patch in self.lock["patches"]:
            if self.patch_state(patch, reverse=True).returncode:
                raise RuntimeError("Custom patches are not all applied; run patch first")
        self.resources(compile_work=not self.options.gen_only)
        if self.options.regen or not (self.output / "args.gn").exists():
            self.generate()
        self.verify_config()
        if self.options.gen_only:
            say("Configuration verified (--gen-only); compilation and runtime verification skipped")
            return
        ninja = self.depot / ("autoninja.bat" if os.name == "nt" else "autoninja")
        command = (["cmd", "/c", str(ninja)] if os.name == "nt" else [str(ninja)])
        self.execute(command + ["-C", self.output, "-j%d" % self.jobs] + self.ninja_targets(), self.src, low_priority=True, guard=True)
        self.resources()
        self.execute([sys.executable, "make_distrib.py", "--output-dir=" + str(self.cef / "binary_distrib"), "--ninja-build",
                      "--allow-partial", "--no-symbols", "--no-docs"] + self.flags, self.cef / "tools", low_priority=True)
        validate_layout(self.distrib, self.target, self.lock)
        write_manifest(self.distrib, self.target, self.lock, "patched", patches=self.lock["patches"],
                       cef_commit=self.lock["cef"]["commit"], chromium_commit=self.lock["chromium"]["commit"],
                       depot_tools_commit=self.lock["depot_tools"]["commit"], gn_args_sha256=digest_file(self.output / "args.gn"),
                       lock_sha256=digest_file(self.options.lock))
        say("distribution=" + str(self.distrib))

    def install(self):
        source = pathlib.Path(self.options.distribution or self.distrib).resolve()
        inspect(source, self.target, self.lock, require_manifest=True)
        destination_root = pathlib.Path(self.options.dest or HOST / "third_party").resolve()
        destination_root.mkdir(parents=True, exist_ok=True)
        require_space(destination_root, sum(item.stat().st_size for item in source.rglob("*") if item.is_file() and not item.is_symlink()))
        with tempfile.TemporaryDirectory(prefix=".cef-install-", dir=destination_root) as temporary:
            staged = pathlib.Path(temporary) / source.name
            shutil.copytree(source, staged, symlinks=True)
            inspect(staged, self.target, self.lock, require_manifest=True)
            destination = destination_root / ("cef_binary_%s_%s" % (self.lock["cef"]["version"], self.target))
            backup = activate(staged, destination, self.options.replace)
        say("installed=%s backup=%s" % (destination, backup or "none"))
        say("Re-run CMake configuration on the existing host build directory and rebuild incrementally without deleting the build directory. Run engine, sandbox, and profile acceptance tests after switching.")


@contextlib.contextmanager
def build_lease(root):
    root.mkdir(parents=True, exist_ok=True)
    with (root / ".vlx-build.lock").open("a+b") as lease:
        if os.name == "nt":
            import msvcrt
            lease.seek(0)
            if lease.read(1) == b"":
                lease.write(b"0")
                lease.flush()
            lease.seek(0)
            msvcrt.locking(lease.fileno(), msvcrt.LK_NBLCK, 1)
        else:
            import fcntl
            fcntl.flock(lease.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)
        try:
            yield
        finally:
            if os.name == "nt":
                lease.seek(0)
                msvcrt.locking(lease.fileno(), msvcrt.LK_UNLCK, 1)
            else:
                fcntl.flock(lease.fileno(), fcntl.LOCK_UN)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=("describe", "check", "verify-patches", "verify-config", "sync", "finish-sync", "patch", "build", "install", "inspect"))
    parser.add_argument("--target")
    parser.add_argument("--lock", type=pathlib.Path, default=DEFAULT_LOCK)
    parser.add_argument("--build-root", type=pathlib.Path)
    parser.add_argument("--jobs", type=int)
    parser.add_argument("--timeout", type=int, default=86400)
    parser.add_argument("--offline", action="store_true")
    parser.add_argument("--gen-only", action="store_true")
    parser.add_argument("--regen", action="store_true")
    parser.add_argument("--distribution", type=pathlib.Path)
    parser.add_argument("--dest", type=pathlib.Path)
    parser.add_argument("--replace", action="store_true")
    options = parser.parse_args()
    if options.timeout <= 0:
        parser.error("timeout must be a positive integer")
    try:
        build = Build(options)
        if options.action == "describe":
            print(json.dumps(build.describe(), ensure_ascii=False, indent=2))
        elif options.action == "inspect":
            print(json.dumps(inspect(options.distribution or HOST / "third_party" / build.distrib.name, build.target, build.lock), ensure_ascii=False, indent=2))
        elif options.action in ("sync", "finish-sync", "patch", "build", "install"):
            # Global machine lock prevents concurrent heavy Chromium builds across different build roots.
            with build_lease(pathlib.Path.home() / "Temp/vlxbrowser-cef-build-lease"):
                with build_lease(build.root):
                    getattr(build, options.action.replace("-", "_"))()
        else:
            getattr(build, options.action.replace("-", "_"))()
    except (OSError, ValueError, KeyError, RuntimeError, subprocess.TimeoutExpired) as exc:
        say("action_failed=%s reason=%s" % (options.action, exc), "ERROR")
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
