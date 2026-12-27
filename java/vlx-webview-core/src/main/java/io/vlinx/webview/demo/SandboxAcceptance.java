package io.vlinx.webview.demo;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.EngineOptions;
import io.vlinx.webview.SandboxProbe;
import io.vlinx.webview.js.JsPromise;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Cross-platform renderer sandbox acceptance suite: verifies renderer self-reported sandbox state,
 * side-by-side read access to a real host file with sandboxing enabled vs. disabled, and core
 * browser functionality under both configurations. On Linux, additionally verifies kernel-level
 * {@code Seccomp}, {@code NoNewPrivs}, {@code NSpid}, and {@code uid_map} evidence for the renderer
 * process belonging to this host instance.
 *
 * <p>Runs headlessly without opening a window. Exits with code 0 when all checks pass, or 1 on
 * failure. To verify fail-fast startup when sandboxing is unavailable, pass
 * {@code -Dvlxwebview.sandboxUnsupportedHost=<path to restricted launcher or non-sandboxed host>}.
 * The restricted launcher must forward arguments verbatim and restrict sandbox capabilities only
 * for the child process without modifying system-wide settings.
 */
public final class SandboxAcceptance {
    private static final List<String> failures = new ArrayList<>();
    private static final String OS = System.getProperty("os.name", "").toLowerCase();

    public static void main(String[] args) throws Exception {
        Path host = BrowserOptions.defaultHostExecutable();
        if (host == null) {
            System.err.println("Host executable not found; specify via -Dvlxwebview.host=<path>");
            System.exit(2);
        }
        Path parent = Path.of(System.getProperty("user.home"), "Temp", "vlx-webview-sandbox-acceptance");
        Files.createDirectories(parent);
        Path directory = Files.createTempDirectory(parent, "run-");
        // Intentional non-ASCII UTF-8 filename to exercise multi-byte filesystem path probing in the native renderer.
        Path file = directory.resolve("\u63a2\u6d4b\u6587\u4ef6.txt");
        Files.writeString(file, "sandbox probe", StandardCharsets.UTF_8);
        try {
            check(host, file, false);
            check(host, file, true);
            String unsupported = System.getProperty("vlxwebview.sandboxUnsupportedHost");
            if (unsupported != null) {
                checkUnsupported(Path.of(unsupported), file);
            } else if (!OS.contains("mac")) {
                System.out.println("Unsupported-sandbox fail-fast scenario not executed: pass -Dvlxwebview.sandboxUnsupportedHost to run");
            }
        } finally {
            Files.deleteIfExists(file);
            Files.deleteIfExists(directory);
        }
        if (failures.isEmpty()) {
            System.out.println("All executed sandbox checks passed");
            System.exit(0);
        }
        System.out.println("Failed " + failures.size() + " check(s):");
        failures.forEach(item -> System.out.println("  - " + item));
        System.exit(1);
    }

    private static void check(Path host, Path file, boolean disabled) throws Exception {
        System.out.println(disabled ? "\n2. disableSandbox(): sandbox disabled" : "\n1. Default options: sandbox enabled");
        EngineOptions engine = disabled ? EngineOptions.builder().disableSandbox().build()
                : EngineOptions.builder().build();
        report("isSandboxDisabled() matches configured option", engine.isSandboxDisabled() == disabled);
        report("Java process can read probe file directly", "sandbox probe".equals(Files.readString(file)));
        try (Browser browser = launch(host, engine)) {
            SandboxProbe probe = browser.probeSandbox(file).get(10, TimeUnit.SECONDS);
            System.out.println("  Probe result: " + probe);
            checkProcessEvidence(browser, probe, !disabled);
            report("Renderer self-reported sandbox state matches option", probe.state() == (disabled
                    ? SandboxProbe.State.NOT_SANDBOXED : SandboxProbe.State.SANDBOXED));
            report(disabled ? "Renderer process can read probe file when unsandboxed"
                            : "Renderer process is denied access to probe file when sandboxed",
                    probe.fileReadable() == disabled);
            if (!disabled) {
                report("Denial errno reflects OS permission enforcement", probe.detail().contains("errno 1)")
                        || probe.detail().contains("errno 13)"));
            }
            Object sum = browser.executeJavaScript("1 + 1").get(10, TimeUnit.SECONDS);
            report("Page JavaScript execution works normally", sum instanceof Number number && number.intValue() == 2);
            browser.bindFunction("sandboxEcho", arguments -> arguments.get(0));
            CompletableFuture<Object> echoed = new CompletableFuture<>();
            try (JsPromise promise = (JsPromise) browser.executeJavaScript(
                    "window.vlx.sandboxEcho('bridge')").get(10, TimeUnit.SECONDS);
                 JsPromise derived = promise.then(arguments -> { echoed.complete(arguments[0]); return null; },
                         arguments -> { echoed.completeExceptionally(new IllegalStateException(
                                 String.valueOf(arguments[0]))); return null; })) {
                report("Bidirectional JS-Java bridge works normally", "bridge".equals(echoed.get(10, TimeUnit.SECONDS)));
            }
            report("DOM main document is accessible", browser.mainFrame().flatMap(frame -> frame.document()).isPresent());
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (browser.frameBuffer().hostSequence() == 0 && System.nanoTime() < deadline) {
                Thread.sleep(20);
            }
            report("Off-screen frame rendered into shared memory", browser.frameBuffer().hostSequence() > 0);
        }
    }

    private static Browser launch(Path host, EngineOptions engine) throws Exception {
        CompletableFuture<Void> loaded = new CompletableFuture<>();
        Browser browser = Browser.launch(BrowserOptions.builder().hostExecutable(host)
                .url("data:text/html,<title>sandbox</title><p>sandbox acceptance</p>")
                .size(640, 480).engine(engine)
                .inheritHostOutput(Boolean.getBoolean("vlxwebview.hostLog"))
                .listener(event -> {
                    if (event instanceof BrowserEvent.LoadFinished) {
                        loaded.complete(null);
                    }
                }).build());
        try {
            loaded.get(30, TimeUnit.SECONDS);
            return browser;
        } catch (Exception failure) {
            browser.close();
            throw failure;
        }
    }

    /** Inspects only descendants of the current host process tree, never scanning unrelated browsers or Electron apps. */
    private static void checkProcessEvidence(Browser browser, SandboxProbe probe, boolean enabled)
            throws IOException {
        List<ProcessHandle> children = ProcessHandle.of(browser.hostProcessId())
                .map(host -> host.descendants().toList()).orElse(List.of());
        if (OS.contains("linux")) {
            Matcher identity = Pattern.compile("(?:^|;\\s*)cefChildId=(\\d+)(?:;|$)")
                    .matcher(probe.detail());
            boolean identified = identity.find();
            report("Probe reports CEF renderer child identity", identified);
            if (!identified) {
                return;
            }
            String rendererId = identity.group(1);
            List<ProcessHandle> matches = new ArrayList<>();
            for (ProcessHandle child : children) {
                Path proc = Path.of("/proc", Long.toString(child.pid()));
                try {
                    // Chromium's setproctitle may pack multiple flags into a single argv slot; normalize NULs to spaces.
                    String arguments = " " + Files.readString(proc.resolve("cmdline"))
                            .replace('\0', ' ') + " ";
                    if (!arguments.contains(" --type=renderer ")
                            || !arguments.contains(" --renderer-client-id=" + rendererId + " ")) {
                        continue;
                    }
                    String[] ids = status(proc.resolve("status")).getOrDefault("NSpid", "")
                            .trim().split("\\s+");
                    if (ids[ids.length - 1].equals(Long.toString(probe.rendererProcessId()))) {
                        matches.add(child);
                    }
                } catch (IOException ignored) {
                    // Exited helper candidates are skipped; exactly one live renderer match must remain.
                }
            }
            report("CEF child ID and namespace PID uniquely identify the renderer process under this host", matches.size() == 1);
            if (matches.size() != 1) {
                return;
            }
            long pid = matches.get(0).pid();
            Path proc = Path.of("/proc", Long.toString(pid));
            Map<String, String> values = status(proc.resolve("status"));
            String nspid = values.getOrDefault("NSpid", "");
            String uidMap = Files.readString(proc.resolve("uid_map")).trim().replaceAll("\\s+", " ");
            String ownUidMap = Files.readString(Path.of("/proc/self/uid_map")).trim().replaceAll("\\s+", " ");
            System.out.println("  Kernel evidence: hostPid=" + browser.hostProcessId() + "; rendererPid=" + pid
                    + "; NSpid=" + nspid + "; Seccomp=" + values.get("Seccomp")
                    + "; NoNewPrivs=" + values.get("NoNewPrivs") + "; uid_map=" + uidMap);
            if (enabled) {
                report("Seccomp filter mode (2) is active", "2".equals(values.get("Seccomp")));
                report("NoNewPrivs is 1", "1".equals(values.get("NoNewPrivs")));
                report("Renderer runs in an isolated PID namespace", nspid.trim().split("\\s+").length > 1);
                report("Renderer runs in a user namespace mapping distinct from Java", !uidMap.equals(ownUidMap));
            } else {
                report("Renderer shares PID namespace with Java", nspid.trim().split("\\s+").length == 1);
                report("Renderer shares user namespace mapping with Java", uidMap.equals(ownUidMap));
                // Do not require Seccomp=0 when disabled because container/launcher environments may apply an inherited seccomp filter.
            }
            return;
        }
        report("Probe renderer PID belongs to a child helper of this host", children.stream()
                .anyMatch(child -> child.pid() == probe.rendererProcessId()));
        List<String> renderers = children.stream()
                .map(child -> String.join(" ", child.info().arguments().orElse(new String[0])))
                .filter(line -> line.contains("--type=renderer")).toList();
        if (!renderers.isEmpty()) {
            report(enabled ? "Renderer command line omits --no-sandbox" : "Renderer command line includes --no-sandbox",
                    renderers.stream().allMatch(line -> line.contains("--no-sandbox") != enabled));
            if (OS.contains("mac") && enabled) {
                report("Renderer command line includes --seatbelt-client", renderers.stream()
                        .allMatch(line -> line.contains("--seatbelt-client")));
            }
        } else {
            System.out.println("  OS did not expose child command-line arguments; relying on renderer self-report and file-access probe");
        }
    }

    private static Map<String, String> status(Path path) throws IOException {
        Map<String, String> values = new LinkedHashMap<>();
        for (String line : Files.readAllLines(path)) {
            int colon = line.indexOf(':');
            if (colon > 0) {
                values.put(line.substring(0, colon), line.substring(colon + 1).trim());
            }
        }
        return values;
    }

    private static void checkUnsupported(Path host, Path file) throws Exception {
        System.out.println("\n3. Sandbox unavailable: fails fast by default, succeeds when explicitly disabled");
        long started = System.nanoTime();
        String failure = null;
        try (Browser browser = Browser.launch(BrowserOptions.builder().hostExecutable(host)
                .startupTimeout(Duration.ofSeconds(15))
                .inheritHostOutput(Boolean.getBoolean("vlxwebview.hostLog")).build())) {
            report("Default launch must not succeed when sandbox is unavailable", false);
        } catch (IOException expected) {
            failure = expected.getMessage();
            System.out.println("  Java startup error: " + failure);
        }
        long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        report("Failure returned within 10 seconds (" + elapsed + " ms)", elapsed < 10000);
        report("Java error includes sandbox failure reason and exit code",
                failure != null && failure.toLowerCase(java.util.Locale.ROOT).contains("sandbox")
                        && failure.contains("exitCode="));
        try (Browser browser = launch(host, EngineOptions.builder().disableSandbox().build())) {
            SandboxProbe probe = browser.probeSandbox(file).get(10, TimeUnit.SECONDS);
            System.out.println("  Probe under restricted host with explicit disableSandbox(): " + probe);
            report("Explicit disableSandbox() launches and reads probe file in restricted environment",
                    probe.state() == SandboxProbe.State.NOT_SANDBOXED && probe.fileReadable());
        }
    }

    private static void report(String what, boolean ok) {
        System.out.println((ok ? "  [PASS] " : "  [FAIL] ") + what);
        if (!ok) {
            failures.add(what);
        }
    }

    private SandboxAcceptance() { }
}
