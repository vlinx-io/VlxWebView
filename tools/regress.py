#!/usr/bin/env python3
"""Full regression runner covering demo, integration, and UI toolkit acceptance suites across macOS, Windows, and Linux.

Usage (from repository root):

    python3 tools/regress.py [--host HOST] [--out OUT_DIR] [--patched] [--only NAME,...] [--no-clean]

- Compiles Java modules first (`mvn clean compile`, or `mvn compile` with `--no-clean`) to avoid testing stale classes;
  build the native host beforehand (see docs/testing.md).
- Prints one line per acceptance suite: `<name> exit <code> :: <summary>`. Full logs are written to `<out>/<name>.log`.
- `--patched`: pass when the host is built against patched CEF to additionally run patched-only tests
  (autofill load timing, folder upload). Without `--patched`, tests hitting patched-only capabilities
  (spell checking, autofill, password store, extensions) are reported as `needs-patched-cef` instead of failures.
- On Linux, run inside an X display (use `xvfb-run` for headless environments). On Windows, run in an
  interactive console desktop session (session 0 over SSH cannot open GUI windows).
- On timeout or interrupt, terminates only the process tree spawned by this script, never unrelated processes by name.
"""

import argparse
import os
import pathlib
import platform
import shutil
import signal
import subprocess
import sys
import time

ROOT = pathlib.Path(__file__).resolve().parent.parent
JAVA = ROOT / "java"
SEP = os.pathsep
SYSTEM = platform.system()  # Darwin / Windows / Linux

# Integration acceptance tests requiring no arguments, running on the core classpath
CORE = """CookieBuilderValueAcceptance ModifierFontValueAcceptance ZoomLevelValueAcceptance JsObjectFrameAcceptance
CookieStoreAcceptance JsCollectionsAcceptance DomAttributesSearchAcceptance DomFormControlsAcceptance DomNodeAcceptance
JsObjectMembersAcceptance JsScriptValuesAcceptance JsArgumentsAcceptance EditorCommandAcceptance DomInputEventsAcceptance
UiInputEventsAcceptance NavigationAcceptance TextFinderAcceptance DialogCallbacksAcceptance JsAccessibleTypesAcceptance
PermissionCallbackAcceptance AuthCallbackAcceptance ExternalAppCallbackAcceptance FileCallbacksAcceptance
DownloadCallbackAcceptance InputCallbacksAcceptance NavigationEventsAcceptance TouchEventsAcceptance BrowserEventsAcceptance
BrowserStateAcceptance DomLeftoversAcceptance SyncServicesAcceptance FrameSyncAcceptance DomEventsAcceptance
UploadDataAcceptance NetworkCallbacksAcceptance CookieCallbacksAcceptance TlsCallbacksAcceptance ContextMenuCallbackAcceptance
SettingsAcceptance EngineOptionsShapeAcceptance BrowserMethodsAcceptance ProfilePreferencesAcceptance
UploadBytesCallbacksAcceptance AutofillDataAcceptance PasswordStoreAcceptance EnvironmentFontSizeAcceptance
SpellCheckSwitchAcceptance ProxyAcceptance TouchParamsAcceptance SandboxOptionAcceptance UrlRequestJobAcceptance
ErrorPageAcceptance VersionInfoAcceptance ElementRectAcceptance IgnoreSpellingAcceptance RenderProcessTerminatedAcceptance
NetTypedEventsAcceptance BrowserClosedAcceptance FullScreenAcceptance DevToolsServiceAcceptance SubscriptionAcceptance
EngineOptionsEffectsAcceptance EngineAcceptance EngineServicesAcceptance EnginePopupAcceptance EngineEventsAcceptance
EnginePermissionsAcceptance EngineZoomLevelsAcceptance EngineThemeAcceptance EngineNetworkAcceptance
EnginePluginSettingsAcceptance StartNavigationAcceptance InjectCssAcceptance RenderProcessEnvironmentAcceptance
EnumValuesAcceptance DisplayScaleAcceptance NetworkPredictionAcceptance EngineHttpAuthCacheAcceptance
FocusFaviconEventsAcceptance JsSyncCallAcceptance RuntimeStorageCloseSettingsAcceptance PageTypeAcceptance
FormRepostAcceptance InjectTimingAcceptance SelectColorAcceptance""".split()

# Integration acceptance tests taking an empty scratch directory as argv[0]
WITH_DIR = """InputFileAcceptance MixedContentAcceptance UserDataDirAcceptance EngineProfilesAcceptance EngineDownloadsAcceptance
EngineAutofillDataAcceptance EngineExtensionsAcceptance EngineServiceOwnersAcceptance EnginePasswordStoreAcceptance
ChromiumDirAcceptance DiskCacheSizeAcceptance PrintAcceptance""".split()

PATCHED_ONLY = ["AutofillLoadTimingAcceptance", "FolderUploadAcceptance"]
# Error returned by the host on stock CEF when invoking patched-only capabilities (see kUnsupported in native/host/src/profile_services.cc)
NEEDS_PATCH = "The current engine does not support this capability"
SWING = """SwingDefaultDialogsAcceptance SwingDefaultFilesAcceptance SwingDefaultContextMenuAcceptance
SwingBrowserViewAcceptance SwingDefaultPopupAcceptance""".split()
FX = "FxDefaultDialogsAcceptance FxDefaultContextMenuAcceptance FxBrowserViewAcceptance FxDefaultPopupAcceptance".split()
SWT = "SwtDefaultDialogsAcceptance SwtBrowserViewAcceptance SwtPageDragAcceptance SwtDefaultPopupAcceptance".split()
DEMO = "JsAcceptance DomAcceptance NetAcceptance ExtrasAcceptance".split()
COMPOSE_KT = ["DragAndDropOptionsIntegrationAcceptanceKt", "ViewStateCloseIntegrationAcceptanceKt"]


def default_host():
    build = ROOT / "native" / "host" / "build" / "Release"
    if SYSTEM == "Darwin":
        return build / "vlxhost.app" / "Contents" / "MacOS" / "vlxhost"
    if SYSTEM == "Windows":
        return build / "vlxhost.exe"
    return build / "vlxhost"


def tool(java_home, name):
    exe = name + (".exe" if SYSTEM == "Windows" else "")
    return str(pathlib.Path(java_home) / "bin" / exe)


def mvn():
    return shutil.which("mvn.cmd" if SYSTEM == "Windows" else "mvn") or "mvn"


def module_classpath(module):
    """Module target/classes plus its dependencies. Dependencies are resolved for the current
    platform by Maven during compilation into target/vlx-classpath.txt (JavaFX, SWT, and Skiko
    each pick platform-specific artifacts); core is prepended by the caller."""
    listed = (JAVA / module / "target" / "vlx-classpath.txt").read_text().strip().split(SEP)
    deps = [p for p in listed if p and "vlx-webview-core" not in p]
    return SEP.join([str(JAVA / module / "target" / "classes")] + deps)


def kill_tree(proc):
    if proc.poll() is not None:
        return
    if SYSTEM == "Windows":
        subprocess.run(["taskkill", "/PID", str(proc.pid), "/T", "/F"], capture_output=True)
    else:
        try:
            os.killpg(proc.pid, signal.SIGKILL)
        except ProcessLookupError:
            pass
    proc.wait()


def run(cmd, log, timeout, env=None):
    kwargs = {}
    if SYSTEM == "Windows":
        kwargs["creationflags"] = subprocess.CREATE_NEW_PROCESS_GROUP | 0x00004000  # BELOW_NORMAL_PRIORITY_CLASS
    else:
        kwargs["start_new_session"] = True
    # If main() throws while a Browser remains open, the JVM will not exit on its own because host channel
    # threads remain active. Grant a 5-second grace period after an uncaught main exception, then terminate as exit 1.
    deadline = time.time() + timeout
    with open(log, "wb") as handle:
        proc = subprocess.Popen(cmd, stdout=handle, stderr=subprocess.STDOUT, cwd=str(ROOT), env=env, **kwargs)
        failed_at = None
        try:
            while True:
                try:
                    return proc.wait(timeout=1)
                except subprocess.TimeoutExpired:
                    pass
                now = time.time()
                if failed_at is None and b'Exception in thread "main"' in pathlib.Path(log).read_bytes():
                    failed_at = now
                if failed_at is not None and now - failed_at > 5:
                    kill_tree(proc)
                    return 1
                if now > deadline:
                    kill_tree(proc)
                    return 124
        except KeyboardInterrupt:
            kill_tree(proc)
            raise


def summary(log, demo):
    lines = pathlib.Path(log).read_text(encoding="utf-8", errors="replace").splitlines()
    if demo:
        return lines[-1] if lines else ""
    for line in lines:
        if any(key in line for key in ("RESULT", "AssertionError", "Exception in", "FAIL")):
            return line.strip()
    return lines[-1].strip() if lines else ""


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--host", type=pathlib.Path, default=default_host())
    parser.add_argument("--out", type=pathlib.Path, default=pathlib.Path.home() / "Temp" / "vlxb-regress")
    parser.add_argument("--java-home", default=os.environ.get("JAVA_HOME"))
    parser.add_argument("--patched", action="store_true")
    parser.add_argument("--only", default="")
    parser.add_argument("--no-clean", action="store_true")
    options = parser.parse_args()
    if not options.java_home:
        sys.exit("JAVA_HOME or --java-home (JDK 17) must be set")
    if not options.host.exists():
        sys.exit("Host executable not found: %s" % options.host)
    only = set(filter(None, options.only.split(",")))
    out = options.out.resolve()
    classes = out / "classes"
    shutil.rmtree(classes, ignore_errors=True)
    classes.mkdir(parents=True)
    env = dict(os.environ, JAVA_HOME=options.java_home)
    env["PATH"] = str(pathlib.Path(options.java_home) / "bin") + SEP + env.get("PATH", "")
    if SYSTEM == "Linux":
        env.setdefault("GDK_BACKEND", "x11")
    java, javac = tool(options.java_home, "java"), tool(options.java_home, "javac")

    # Compile Java modules and write each module's dependency classpath; within the same reactor core resolves to its target/classes
    goals = ([] if options.no_clean else ["clean"]) + ["compile", "dependency:build-classpath",
                                                      "-Dmdep.outputFile=target/vlx-classpath.txt"]
    code = subprocess.run([mvn(), "-B", "-q", "-f", str(JAVA / "pom.xml"), *goals], env=env).returncode
    if code != 0:
        print("BUILD java failed")
        return 3
    print("BUILD ok  host=%s" % options.host, flush=True)

    core = str(JAVA / "vlx-webview-core" / "target" / "classes")
    cps = {"core": core}
    for key, module in (("swing", "vlx-webview-swing"), ("fx", "vlx-webview-javafx"), ("swt", "vlx-webview-swt"),
                        ("compose", "vlx-webview-compose")):
        cps[key] = core + SEP + module_classpath(module)
    sysprops = ["-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dvlxwebview.host=" + str(options.host)]
    integration = ROOT / "tools" / "integration"
    results = []

    def wanted(name):
        return not only or name in only

    def compile_and_run(name, cp, args=(), timeout=300, extra=(), pkg="io.vlinx.webview.integration."):
        if not wanted(name):
            return
        log = out / (name + ".log")
        compiled = subprocess.run([javac, "-encoding", "UTF-8", "-d", str(classes), "-cp", cp,
                                   str(integration / (name + ".java"))], capture_output=True, text=True)
        if compiled.returncode != 0:
            log.write_text(compiled.stdout + compiled.stderr, encoding="utf-8")
            line = "%s compile failed :: %s" % (name, (compiled.stdout + compiled.stderr).strip().splitlines()[0])
        else:
            code = run([java, *extra, *sysprops, "-cp", str(classes) + SEP + cp, pkg + name, *args], log, timeout, env)
            if code != 0 and not options.patched and NEEDS_PATCH in log.read_text(encoding="utf-8", errors="replace"):
                # On stock CEF, capabilities requiring patched CEF (spell checking, autofill, password store, extensions) are tracked separately rather than counted as failures
                line = "%s needs-patched-cef :: %s" % (name, summary(log, False))
            else:
                line = "%s exit %d :: %s" % (name, code, summary(log, False))
        results.append(line)
        print(line, flush=True)

    def scratch(name):
        work = out / (name + "-work")
        shutil.rmtree(work, ignore_errors=True)
        return str(work)

    for name in DEMO:
        if wanted(name):
            log = out / (name + ".log")
            code = run([java, *sysprops, "-cp", core, "io.vlinx.webview.demo." + name], log, 600, env)
            line = "%s exit %d :: %s" % (name, code, summary(log, True))
            results.append(line)
            print(line, flush=True)
    for name in CORE:
        compile_and_run(name, core)
    for name in WITH_DIR:
        compile_and_run(name, core, args=[scratch(name)])
    if wanted("JavaAccessAcceptance"):
        compile_and_run("JavaAccessAcceptance", core, timeout=120, pkg="io.vlinx.webview.")
    if wanted("EventModifiersAcceptance"):
        compile_and_run("EventModifiersAcceptance", core, args=[str(options.host), scratch("EventModifiersAcceptance")])
    if wanted("BeforeUnloadCloseAcceptance"):
        compile_and_run("BeforeUnloadCloseAcceptance", core, args=[str(options.host), scratch("BeforeUnloadCloseAcceptance")],
                        pkg="")
    if options.patched:
        for name in PATCHED_ONLY:
            compile_and_run(name, core, args=[scratch(name)], timeout=400)
        compile_and_run("SwingFolderUploadAcceptance", cps["swing"], args=[scratch("SwingFolderUploadAcceptance")])
    for name in SWING:
        compile_and_run(name, cps["swing"])
    for name in FX:
        compile_and_run(name, cps["fx"])
    compile_and_run("PageDragAcceptance", cps["fx"] + SEP + cps["swing"])
    compile_and_run("DragAndDropOptionsAcceptance", cps["compose"], timeout=60)
    compile_and_run("ComposeBitmapImageAcceptance", cps["compose"], timeout=60, extra=["-Djava.awt.headless=true"])
    for name in COMPOSE_KT:
        if wanted(name):
            log = out / (name + ".log")
            code = run([java, "-Djava.awt.headless=true", *sysprops, "-cp", cps["compose"],
                        "io.vlinx.webview.compose." + name], log, 200, env)
            line = "%s exit %d :: %s" % (name, code, summary(log, True))
            results.append(line)
            print(line, flush=True)
    swt_extra = ["-XstartOnFirstThread"] if SYSTEM == "Darwin" else []
    for name in SWT:
        compile_and_run(name, cps["swt"], extra=swt_extra)

    passed = sum(1 for line in results if " exit 0 " in line)
    patched = sum(1 for line in results if " needs-patched-cef " in line)
    failed = len(results) - passed - patched
    print("TOTAL %d passed=%d failed=%d needs-patched-cef=%d" % (len(results), passed, failed, patched), flush=True)
    return 0 if failed == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
