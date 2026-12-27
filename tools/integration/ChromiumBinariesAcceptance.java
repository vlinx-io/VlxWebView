package io.vlinx.webview.integration;

import io.vlinx.webview.Browser;
import io.vlinx.webview.ChromiumBinaries;
import io.vlinx.webview.ChromiumBinariesDeliveryException;
import io.vlinx.webview.Engine;
import io.vlinx.webview.EngineOptions;
import io.vlinx.webview.RenderingMode;
import io.vlinx.webview.os.Environment;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Verifies that the native host is distributed in platform binary jars (vlx-webview-mac-arm / -win64 / -linux64)
 * and extracted at runtime, matching JxBrowser's binary delivery model.
 *
 * <p>Run with {@code vlx-webview-core} and the platform binary jar on the classpath, with {@code vlxwebview.host}
 * <b>unset</b>, and {@code -Djava.io.tmpdir} pointing to an empty directory so default extraction lands there.
 * Pass an empty working directory as the single CLI argument.
 */
public final class ChromiumBinariesAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static Path host(Path dir) {
        if (Environment.isMac()) return dir.resolve("vlxhost.app/Contents/MacOS/vlxhost");
        return dir.resolve(Environment.isWindows() ? "vlxhost.exe" : "vlxhost");
    }

    public static void main(String[] args) throws Exception {
        if (System.getProperty("vlxwebview.host") != null || System.getenv("VLXWEBVIEW_HOST") != null) {
            throw new IllegalStateException("This test requires vlxwebview.host / VLXWEBVIEW_HOST to be unset");
        }
        Path work = Path.of(args[0]).toAbsolutePath();
        Files.createDirectories(work);

        check("VersionInfo.chromiumVersion() reads version from binary jar before extraction",
                io.vlinx.webview.VersionInfo.chromiumVersion().matches("\\d+\\.\\d+\\.\\d+\\.\\d+"));

        Path first = work.resolve("first");
        ChromiumBinaries.deliverTo(first);
        check("deliverTo extracts executable host", Files.isRegularFile(host(first)) && Files.isExecutable(host(first)));
        check("license files are extracted alongside host", Files.isRegularFile(first.resolve("licenses/CEF-LICENSE.txt"))
                && Files.isRegularFile(first.resolve("licenses/Chromium-CREDITS.html")));
        check("completion marker is written after extraction", Files.isRegularFile(first.resolve(".vlx-webview-binaries")));
        if (Environment.isMac()) {
            Path framework = first.resolve("vlxhost.app/Contents/Frameworks/Chromium Embedded Framework.framework");
            check("macOS framework symlinks are preserved verbatim", Files.isSymbolicLink(framework.resolve("Versions/Current"))
                    && Files.readSymbolicLink(framework.resolve("Versions/Current")).toString().equals("A")
                    && Files.isRegularFile(framework.resolve("Chromium Embedded Framework")));
            try (var helpers = Files.list(first.resolve("vlxhost.app/Contents/Frameworks"))) {
                check("all five helper bundles are present", helpers.filter(p -> p.getFileName().toString().contains("Helper")).count() == 5);
            }
        } else {
            check("engine resources are extracted alongside host", Files.isRegularFile(first.resolve("resources.pak"))
                    && Files.isDirectory(first.resolve("locales")));
        }
        check("no leftover temp directory remains after extraction", !Files.exists(work.resolve("first.tmp-" + ProcessHandle.current().pid())));

        long stamp = Files.getLastModifiedTime(host(first)).toMillis();
        Thread.sleep(1100);
        ChromiumBinaries.deliverTo(first);
        check("deliverTo on an already-extracted directory does not overwrite", Files.getLastModifiedTime(host(first)).toMillis() == stamp);

        Path shared = work.resolve("shared");
        List<Thread> threads = new ArrayList<>();
        List<Throwable> errors = java.util.Collections.synchronizedList(new ArrayList<>());
        for (int i = 0; i < 4; i++) {
            Thread t = new Thread(() -> {
                try {
                    ChromiumBinaries.deliverTo(shared);
                } catch (Throwable e) {
                    errors.add(e);
                }
            });
            threads.add(t);
            t.start();
        }
        for (Thread t : threads) t.join();
        check("four threads extracting concurrently to the same directory all succeed", errors.isEmpty() && Files.isRegularFile(host(shared)));

        Path empty = work.resolve("custom-empty");
        try {
            ChromiumBinaries.deliverTo(empty, dir -> { });
            check("custom delivery without host throws ChromiumBinariesDeliveryException", false);
        } catch (ChromiumBinariesDeliveryException e) {
            check("custom delivery without host throws ChromiumBinariesDeliveryException", true);
        }
        try {
            ChromiumBinaries.deliverTo(work.resolve("custom-throws"), dir -> { throw new IllegalStateException("download failed"); });
            check("custom delivery exception is wrapped in ChromiumBinariesDeliveryException", false);
        } catch (ChromiumBinariesDeliveryException e) {
            check("custom delivery exception is wrapped in ChromiumBinariesDeliveryException", e.getCause() instanceof IllegalStateException);
        }
        Path custom = work.resolve("custom-ok");
        ChromiumBinaries.deliverTo(custom, ChromiumBinaries::deliverTo);
        check("custom delivery succeeds after placing host", Files.isRegularFile(host(custom)));
        AtomicBoolean called = new AtomicBoolean();
        ChromiumBinaries.deliverTo(first, dir -> called.set(true));
        check("custom delivery is skipped when host already exists", !called.get());

        Path engineDir = work.resolve("engine-dir");
        try (Engine engine = Engine.newInstance(EngineOptions.newBuilder(RenderingMode.OFF_SCREEN).chromiumDir(engineDir).build())) {
            Browser browser = engine.newBrowser();
            browser.navigation().loadUrlAndWait("data:text/html,<title>bundled</title>");
            check("engine extracts into empty chromiumDir before launching", Files.isRegularFile(host(engineDir)) && "bundled".equals(browser.title()));
        }

        Path defaultDir = Environment.defaultChromiumDir();
        check("default directory is VlxWebView/<version> under user temp dir", defaultDir.startsWith(Environment.userTempDir())
                && defaultDir.getParent().getFileName().toString().equals("VlxWebView"));
        try (Engine engine = Engine.newInstance(RenderingMode.OFF_SCREEN)) {
            Browser browser = engine.newBrowser();
            browser.navigation().loadUrlAndWait("data:text/html,<title>default</title>");
            check("engine with default config extracts from classpath and launches", Files.isRegularFile(host(defaultDir)) && "default".equals(browser.title()));
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
