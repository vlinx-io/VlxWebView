package io.vlinx.webview.integration;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.EngineOptions;
import io.vlinx.webview.MissingDependencyException;
import io.vlinx.webview.RenderingMode;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * EngineOptions.chromiumDir: with no explicit host executable the host is found in that directory and a real browser
 * starts from it; an empty directory fails clearly; an explicit host executable still wins. Run with -Dvlxwebview.host
 * pointing at a built host (its Release directory is used as the Chromium directory). Argument: a scratch directory.
 */
public final class ChromiumDirAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static boolean throwsType(Class<? extends Throwable> type, Runnable action) {
        try { action.run(); return false; } catch (RuntimeException e) { return type.isInstance(e); }
    }

    private static String pageText(Browser browser) {
        browser.navigation().loadUrlAndWait("data:text/html,<p id=p>from chromiumDir");
        Object value = browser.mainFrame().orElseThrow().executeJavaScript("document.getElementById('p').textContent");
        return String.valueOf(value);
    }

    public static void main(String[] args) throws Exception {
        Path host = BrowserOptions.defaultHostExecutable();
        // macOS: Release/vlxhost.app/Contents/MacOS/vlxhost; Windows and Linux: Release/vlxhost(.exe)
        Path releaseDir = System.getProperty("os.name").startsWith("Mac")
                ? host.getParent().getParent().getParent().getParent() : host.getParent();
        Path empty = Files.createDirectories(Path.of(args[0]).resolve("empty-chromium"));

        check("not set: null", EngineOptions.newBuilder(RenderingMode.OFF_SCREEN).build().chromiumDir() == null);
        check("chromiumDir(null) -> NPE", throwsType(NullPointerException.class, () -> EngineOptions.newBuilder(RenderingMode.OFF_SCREEN).chromiumDir(null)));
        EngineOptions fromDir = EngineOptions.newBuilder(RenderingMode.OFF_SCREEN).chromiumDir(releaseDir).build();
        check("reads back the directory", fromDir.chromiumDir().equals(releaseDir));

        BrowserOptions options = BrowserOptions.builder().engine(fromDir).url("about:blank").size(300, 200).build();
        System.out.println("OBSERVED host from chromiumDir " + options.hostExecutable());
        check("no explicit host: the host is found in chromiumDir", options.hostExecutable().equals(host));
        Browser browser = Browser.launch(options);
        try {
            check("a real browser starts from chromiumDir and loads a page", pageText(browser).equals("from chromiumDir"));
        } finally {
            browser.close();
        }

        EngineOptions emptyDir = EngineOptions.newBuilder(RenderingMode.OFF_SCREEN).chromiumDir(empty).build();
        boolean missing;
        String message = "";
        try {
            Browser.launch(BrowserOptions.builder().engine(emptyDir).url("about:blank").size(300, 200).build()).close();
            missing = false;
        } catch (MissingDependencyException expected) {
            missing = true;
            message = expected.getMessage();
        }
        System.out.println("OBSERVED empty directory: " + message);
        check("an empty chromiumDir fails with MissingDependencyException naming where it looked", missing && message.contains(empty.toString()));

        Browser explicit = Browser.launch(BrowserOptions.builder().hostExecutable(host).engine(emptyDir).url("about:blank").size(300, 200).build());
        try {
            check("an explicit host executable wins over chromiumDir", pageText(explicit).equals("from chromiumDir"));
        } finally {
            explicit.close();
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
