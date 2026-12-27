package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.Engine;
import io.vlinx.webview.RenderingMode;
import io.vlinx.webview.extensions.Extension;
import io.vlinx.webview.extensions.ExtensionInstallationException;
import io.vlinx.webview.extensions.Extensions;
import io.vlinx.webview.profile.Profile;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.BooleanSupplier;

/**
 * Profile.extensions() in an engine, with the 9.5.0 synchronous Extensions.list / install / uninstall and
 * Extension.extensions / id / name / version: a minimal unpacked extension (a content script adding a marker to pages
 * on 127.0.0.1) installed on a profile with no browser open runs in that profile's browsers, not in another profile's;
 * uninstalled, it stops. Argument: a scratch directory (the extension is written there).
 */
public final class EngineExtensionsAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static boolean throwsType(Class<? extends Throwable> type, Runnable action) {
        try { action.run(); return false; } catch (RuntimeException e) { return type.isInstance(e); }
    }

    private static boolean waitFor(BooleanSupplier condition, long millis) throws InterruptedException {
        long deadline = System.currentTimeMillis() + millis;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) return true;
            Thread.sleep(100);
        }
        return condition.getAsBoolean();
    }

    /** Whether the content script ran on the page, in a fresh browser of the profile (waits up to 5 s for it). */
    private static boolean marked(Profile profile, String page) throws Exception {
        Browser browser = profile.newBrowser();
        try {
            browser.navigation().loadUrlAndWait(page);
            return waitFor(() -> {
                Object value = browser.mainFrame().orElseThrow().executeJavaScript(
                        "String(!!document.getElementById('vlx-extension-mark'))");
                return "true".equals(String.valueOf(value));
            }, 5000);
        } finally {
            browser.close();
        }
    }

    private static Path writeExtension(Path root) throws Exception {
        Path dir = Files.createDirectories(root.resolve("marker-extension"));
        Files.writeString(dir.resolve("manifest.json"), """
                {
                  "manifest_version": 3,
                  "name": "Vlx marker",
                  "version": "1.2.3",
                  "content_scripts": [
                    {"matches": ["http://127.0.0.1/*", "http://127.0.0.1:*/*"], "js": ["content.js"], "run_at": "document_idle"}
                  ]
                }
                """, StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("content.js"), """
                const mark = document.createElement('div');
                mark.id = 'vlx-extension-mark';
                document.documentElement.appendChild(mark);
                """, StandardCharsets.UTF_8);
        return dir;
    }

    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]);
        Path extensionDir = writeExtension(root);
        Path broken = Files.createDirectories(root.resolve("not-an-extension"));
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] bytes = "<!doctype html><body>page".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        String page = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
        Engine engine = Engine.newInstance(RenderingMode.OFF_SCREEN);
        try {
            Profile work = engine.profiles().newProfile("work");
            Extensions extensions = work.extensions();
            int before = extensions.list().size();
            check("the profile's service is the same object each time; install(null) -> NPE",
                    work.extensions() == extensions && throwsType(NullPointerException.class, () -> extensions.install(null)));
            check("a directory without a manifest is refused with ExtensionInstallationException",
                    throwsType(ExtensionInstallationException.class, () -> extensions.install(broken)));

            java.util.List<io.vlinx.webview.extensions.event.ExtensionsEvent> events = new java.util.concurrent.CopyOnWriteArrayList<>();
            extensions.on(io.vlinx.webview.extensions.event.ExtensionInstalled.class, events::add);
            extensions.on(io.vlinx.webview.extensions.event.ExtensionUpdated.class, events::add);
            extensions.on(io.vlinx.webview.extensions.event.ExtensionUninstalled.class, events::add);
            Extension installed = extensions.install(extensionDir);
            System.out.println("OBSERVED installed id " + installed.id() + " name '" + installed.name() + "' version " + installed.version());
            check("install with no browser open returns the extension: id, name and version from its manifest, its Extensions",
                    work.browsers().isEmpty() && installed.id().length() == 32 && installed.name().equals("Vlx marker")
                            && installed.version().equals("1.2.3") && installed.extensions() == extensions);
            check("ExtensionInstalled with the installed extension", events.size() == 1
                    && events.get(0) instanceof io.vlinx.webview.extensions.event.ExtensionInstalled e && e.extension().id().equals(installed.id()));
            check("list() has it", extensions.list().size() == before + 1
                    && extensions.list().stream().anyMatch(e -> e.id().equals(installed.id())));
            check("its content script runs in the profile's browsers", marked(work, page));
            check("another profile does not have it: not listed, does not run",
                    engine.profiles().defaultProfile().extensions().list().stream().noneMatch(e -> e.id().equals(installed.id()))
                            && !marked(engine.profiles().defaultProfile(), page));

            Files.writeString(extensionDir.resolve("manifest.json"),
                    Files.readString(extensionDir.resolve("manifest.json")).replace("\"1.2.3\"", "\"1.2.4\""));
            Extension updated = extensions.install(extensionDir);
            check("installing the same extension again: ExtensionUpdated with the new version, same id", events.size() == 2
                    && events.get(1) instanceof io.vlinx.webview.extensions.event.ExtensionUpdated u
                    && u.extension().id().equals(installed.id()) && u.extension().version().equals("1.2.4") && updated.version().equals("1.2.4"));
            extensions.uninstall(installed);
            check("ExtensionUninstalled with its id", events.size() == 3
                    && events.get(2) instanceof io.vlinx.webview.extensions.event.ExtensionUninstalled g && g.extensionId().equals(installed.id()));
            check("uninstall: gone from list() and no longer runs", extensions.list().stream().noneMatch(e -> e.id().equals(installed.id()))
                    && !marked(work, page));
        } finally {
            engine.close();
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
