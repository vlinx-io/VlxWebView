package io.vlinx.webview.integration;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.Engine;
import io.vlinx.webview.RenderingMode;
import io.vlinx.webview.browser.event.RenderProcessTerminated;
import io.vlinx.webview.callback.SyncCallback;
import io.vlinx.webview.os.Environment;
import io.vlinx.webview.profile.Profile;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

/**
 * RenderProcess.pid, Browser.profile, Environment.userTempDir / defaultChromiumDir and SyncCallback.on:
 * the frame's render process id is a live renderer process of this browser's host (its parent), and killing it ends
 * with RenderProcessTerminated; Browser.profile names the profile the browser uses; the environment directories match
 * 9.5.0 (system temp dir; the directory the host is found in when no chromiumDir is given). Run with -Dvlxwebview.host.
 */
public final class RenderProcessEnvironmentAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static boolean waitFor(BooleanSupplier condition, long millis) throws InterruptedException {
        long deadline = System.currentTimeMillis() + millis;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) return true;
            Thread.sleep(50);
        }
        return condition.getAsBoolean();
    }

    public static void main(String[] args) throws Exception {
        // Environment, as in the 9.5.0 jar: userTempDir is java.io.tmpdir; defaultChromiumDir is where the host is found
        check("userTempDir() is the system temp dir (java.io.tmpdir)",
                Environment.userTempDir().equals(Path.of(System.getProperty("java.io.tmpdir")).toAbsolutePath().normalize()));
        Path host = BrowserOptions.defaultHostExecutable().toAbsolutePath().normalize();
        System.out.println("OBSERVED defaultChromiumDir " + Environment.defaultChromiumDir());
        check("defaultChromiumDir(): the directory the default host is in; a browser started with it as chromiumDir uses that host",
                host.startsWith(Environment.defaultChromiumDir()) && BrowserOptions.builder()
                        .engine(io.vlinx.webview.EngineOptions.newBuilder(RenderingMode.OFF_SCREEN).chromiumDir(Environment.defaultChromiumDir()).build())
                        .build().hostExecutable().toAbsolutePath().normalize().equals(host));

        // SyncCallback.on is the method the engine calls for a synchronous callback
        SyncCallback<String, Integer> length = String::length;
        check("SyncCallback.on(params) returns the callback's answer", length.on("four") == 4);

        Browser browser = Browser.launch(BrowserOptions.builder().hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(300, 200).build());
        try {
            check("a browser started on its own without a profile: profile() is null", browser.profile() == null);
            // the engine normalizes the address (spaces to %20 ...): the wait must still recognize the navigation
            browser.navigation().loadUrlAndWait("data:text/html,<p id=q>with spaces and 'quotes'</p>");
            Object quoted = browser.mainFrame().orElseThrow().executeJavaScript("document.getElementById('q').textContent");
            check("loadUrlAndWait on an address with spaces and quotes completes", String.valueOf(quoted).equals("with spaces and 'quotes'"));
            browser.navigation().loadUrlAndWait("data:text/html,<p>render</p><iframe%20src=about:blank></iframe>");
            int pid = browser.mainFrame().orElseThrow().renderProcess().pid();
            ProcessHandle renderer = ProcessHandle.of(pid).orElse(null);
            String command = renderer == null ? "" : commandLine(renderer);
            // Windows: the arguments can't be read; a vlxhost.exe under this browser's host is its renderer then
            boolean typeRenderer = command == null
                    ? renderer.info().command().orElse("").replace('\\', '/').endsWith("/vlxhost.exe")
                    : command.contains("--type=renderer");
            // macOS and Windows: the host starts its renderers; Linux: they are forked from the host's zygote
            long parent = -1;
            for (ProcessHandle up = renderer == null ? null : renderer.parent().orElse(null); up != null; up = up.parent().orElse(null)) {
                if (up.pid() == browser.hostProcessId()) { parent = up.pid(); break; }
            }
            System.out.println("OBSERVED render pid " + pid + " parent " + parent + " host " + browser.hostProcessId()
                    + " type=renderer " + typeRenderer);
            check("RenderProcess.pid(): a live renderer process (--type=renderer) under this browser's host",
                    renderer != null && renderer.isAlive() && typeRenderer && parent == browser.hostProcessId());
            check("a same-site child frame is in the same render process",
                    browser.mainFrame().orElseThrow().children().get(0).renderProcess().pid() == pid);
            List<RenderProcessTerminated> terminated = new CopyOnWriteArrayList<>();
            browser.on(RenderProcessTerminated.class, terminated::add);
            renderer.destroyForcibly();
            check("killing that process ends in RenderProcessTerminated for this browser", waitFor(() -> terminated.size() == 1, 10000));
        } finally {
            browser.close();
        }

        Engine engine = Engine.newInstance(RenderingMode.OFF_SCREEN);
        try {
            Profile work = engine.profiles().newProfile("work");
            Browser inWork = work.newBrowser();
            Browser inDefault = engine.newBrowser();
            check("Browser.profile(): the profile the engine browser uses (named and default)",
                    inWork.profile() == work && inDefault.profile() == engine.profiles().defaultProfile());
        } finally {
            engine.close();
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }

    /** A process's command line; null on Windows, where the JDK can't read another process's arguments. On Linux
     *  zygote-forked renderers rewrite their title (setproctitle), which ProcessHandle can't split back, so read /proc. */
    private static String commandLine(ProcessHandle process) {
        if (System.getProperty("os.name").startsWith("Linux")) {
            try {
                return new String(java.nio.file.Files.readAllBytes(java.nio.file.Path.of("/proc/" + process.pid() + "/cmdline")),
                        java.nio.charset.StandardCharsets.UTF_8).replace('\0', ' ');
            } catch (java.io.IOException e) {
                return "";
            }
        }
        if (System.getProperty("os.name").startsWith("Windows")) return null;   // the JDK can't read another process's arguments there
        return process.info().commandLine().orElse("");
    }
}
