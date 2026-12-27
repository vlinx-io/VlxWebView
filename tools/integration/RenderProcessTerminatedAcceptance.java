package io.vlinx.webview.integration;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.browser.event.RenderProcessTerminated;
import io.vlinx.webview.browser.event.TerminationStatus;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/**
 * browser.event.RenderProcessTerminated (browser, exitCode, status) and the TerminationStatus enum: the renderer is crashed
 * with DevTools Page.crash, then a fresh renderer is killed by its PID (a child of our own host). The page recovers on reload.
 */
public final class RenderProcessTerminatedAcceptance {
    private static int checks;
    private static Browser browser;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static <T> T waitFor(List<T> list, int millis) throws InterruptedException {
        for (int i = 0; i < millis / 50 && list.isEmpty(); i++) Thread.sleep(50);
        return list.isEmpty() ? null : list.get(0);
    }

    private static String js(String script) {
        Object value = browser.mainFrame().orElseThrow().executeJavaScript(script);
        return String.valueOf(value);
    }

    public static void main(String[] args) throws Exception {
        check("TerminationStatus has the 9.5.0 values in order", java.util.Arrays.toString(TerminationStatus.values()).equals(
                "[NORMAL_TERMINATION, ABNORMAL_TERMINATION, PROCESS_WAS_KILLED, PROCESS_CRASHED, STILL_RUNNING, LAUNCH_FAILED, OOM]"));

        browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(400, 300).build());
        List<RenderProcessTerminated> typed = new CopyOnWriteArrayList<>();
        List<BrowserEvent.RenderProcessChanged> raw = new CopyOnWriteArrayList<>();
        browser.on(RenderProcessTerminated.class, typed::add);
        browser.addListener(e -> {
            if (e instanceof BrowserEvent.RenderProcessChanged c && c.state() == BrowserEvent.RenderProcessState.TERMINATED) raw.add(c);
        });
        try {
            browser.navigation().loadUrlAndWait("data:text/html,<p id=p>alive");
            browser.devToolsCall("Page.crash", "{}").exceptionally(e -> null);
            RenderProcessTerminated crashed = waitFor(typed, 10000);
            BrowserEvent.RenderProcessChanged crashedRaw = waitFor(raw, 2000);
            System.out.println("OBSERVED crash: " + (crashed == null ? "none" : crashed.status() + " exit " + crashed.exitCode())
                    + " raw " + crashedRaw);
            check("Page.crash: RenderProcessTerminated with PROCESS_CRASHED", crashed != null && crashed.status() == TerminationStatus.PROCESS_CRASHED);
            check("browser() is this browser; exitCode() is the engine's code", crashed.browser() == browser
                    && crashedRaw != null && crashed.exitCode() == crashedRaw.errorCode());

            typed.clear();
            raw.clear();
            browser.navigation().loadUrlAndWait("data:text/html,<p id=p>back");
            check("the page recovers on reload", js("document.getElementById('p').textContent").equals("back"));

            int pid = browser.mainFrame().orElseThrow().renderProcess().pid();
            ProcessHandle renderer = ProcessHandle.of(pid).orElseThrow();
            System.out.println("OBSERVED renderer pid " + pid + " " + renderer.info().command().orElse("?"));
            // macOS: the renderer helper app; Windows and Linux: the host binary itself with --type=renderer
            boolean ours = System.getProperty("os.name").startsWith("Mac")
                    ? renderer.info().command().orElse("").contains("vlxhost Helper (Renderer)")
                    : renderer.info().command().orElse("").replace('\\', '/').matches(".*/vlxhost(\\.exe)?")
                            && (commandLine(renderer) == null || commandLine(renderer).contains("--type=renderer"));
            check("the PID belongs to our host's renderer", ours);
            renderer.destroyForcibly();
            renderer.onExit().get(10, TimeUnit.SECONDS);
            RenderProcessTerminated killed = waitFor(typed, 10000);
            BrowserEvent.RenderProcessChanged killedRaw = waitFor(raw, 2000);
            System.out.println("OBSERVED kill: " + (killed == null ? "none" : killed.status() + " exit " + killed.exitCode()) + " raw " + killedRaw);
            check("SIGKILL: RenderProcessTerminated with PROCESS_WAS_KILLED", killed != null && killed.status() == TerminationStatus.PROCESS_WAS_KILLED);
            check("exitCode() matches the engine's code for the kill", killedRaw != null && killed.exitCode() == killedRaw.errorCode());
            browser.navigation().loadUrlAndWait("data:text/html,<p id=p>again");
            check("the page recovers again", js("document.getElementById('p').textContent").equals("again"));
        } finally {
            browser.close();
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
