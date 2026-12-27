package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.EngineOptions;
import io.vlinx.webview.RenderingMode;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * EngineOptions.userDataDir: local storage and a persistent cookie survive closing and relaunching on the same directory,
 * not on another one or without the option; one directory cannot be used by two live browsers; the directory is kept.
 * Argument: a scratch directory (two user data directories are created inside it).
 */
public final class UserDataDirAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static boolean throwsType(Class<? extends Throwable> type, Runnable action) {
        try { action.run(); return false; } catch (RuntimeException e) { return type.isInstance(e); }
    }

    private static Browser launch(Path userDataDir) throws java.io.IOException {
        EngineOptions.Builder engine = EngineOptions.newBuilder(RenderingMode.OFF_SCREEN);
        if (userDataDir != null) engine.userDataDir(userDataDir);
        return Browser.launch(BrowserOptions.builder().hostExecutable(BrowserOptions.defaultHostExecutable())
                .engine(engine.build()).url("about:blank").size(300, 200).build());
    }

    private static String js(Browser browser, String script) {
        Object value = browser.mainFrame().orElseThrow().executeJavaScript(script);
        return String.valueOf(value);
    }

    /** What the page sees: its local storage value and whether the persistent cookie is there. */
    private static String stored(Browser browser, String page) {
        browser.navigation().loadUrlAndWait(page);
        return js(browser, "String(localStorage.getItem('k')) + '|' + (document.cookie.indexOf('c=1') >= 0)");
    }

    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]);
        Path first = root.resolve("data-one");
        Path second = root.resolve("data-two");
        check("not set: null (each browser uses its own temporary directory)", EngineOptions.newBuilder(RenderingMode.OFF_SCREEN).build().userDataDir() == null);
        check("userDataDir(null) -> NPE", throwsType(NullPointerException.class, () -> EngineOptions.newBuilder(RenderingMode.OFF_SCREEN).userDataDir(null)));
        check("reads back as given, relative paths too", EngineOptions.newBuilder(RenderingMode.OFF_SCREEN).userDataDir(Path.of("rel")).build()
                .userDataDir().equals(Path.of("rel")) && EngineOptions.newBuilder(RenderingMode.OFF_SCREEN).userDataDir(first).build().userDataDir().equals(first));

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] bytes = "<!doctype html><p>store".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        String page = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
        try {
            Browser writer = launch(first);
            try {
                check("a fresh directory starts empty", stored(writer, page).equals("null|false"));
                js(writer, "localStorage.setItem('k', 'kept'); document.cookie = 'c=1; max-age=3600; path=/'; 0");
                check("written in this browser", js(writer, "String(localStorage.getItem('k')) + '|' + (document.cookie.indexOf('c=1') >= 0)").equals("kept|true"));
                check("the same directory cannot be used by a second live browser", throwsType(IllegalStateException.class, () -> {
                    try { launch(first).close(); } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
                }));
            } finally {
                writer.close();
            }
            Thread.sleep(500);

            Browser reader = launch(first);
            try {
                String seen = stored(reader, page);
                System.out.println("OBSERVED same directory after relaunch: " + seen);
                check("relaunched on the same directory: local storage and the persistent cookie are still there", seen.equals("kept|true"));
            } finally {
                reader.close();
            }
            Browser other = launch(second);
            try {
                check("another directory does not see them", stored(other, page).equals("null|false"));
            } finally {
                other.close();
            }
            Browser temporary = launch(null);
            Path temporaryDirectory = temporary.instanceDirectory();
            try {
                check("without the option the data is not there either", stored(temporary, page).equals("null|false"));
            } finally {
                temporary.close();
            }
            check("the temporary directory is removed on close; the user data directory is kept",
                    goneSoon(temporaryDirectory) && Files.isDirectory(first) && Files.list(first).findAny().isPresent());
        } finally {
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }

    /** The directory is gone within ten seconds (on Windows files still mapped or open are removed in the background). */
    private static boolean goneSoon(java.nio.file.Path directory) throws InterruptedException {
        for (long until = System.currentTimeMillis() + 10_000; System.currentTimeMillis() < until; Thread.sleep(200)) {
            if (!java.nio.file.Files.exists(directory)) return true;
        }
        return !java.nio.file.Files.exists(directory);
    }
}
