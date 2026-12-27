package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.dom.Document;
import io.vlinx.webview.dom.InputElement;
import io.vlinx.webview.frame.Frame;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * InputElement.file(String...) on a real page: the page sees the files (names, contents read with FileReader),
 * gets input and change events, a second call replaces the selection, and a same-origin iframe works.
 * Argument: a scratch directory for the files.
 */
public final class InputFileAcceptance {
    private static int checks;
    private static Browser browser;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static boolean throwsType(Class<? extends Throwable> type, Runnable action) {
        try { action.run(); return false; } catch (RuntimeException e) { return type.isInstance(e); }
    }

    private static String js(Frame frame, String script) {
        Object value = frame.executeJavaScript(script);
        return String.valueOf(value);
    }

    /** Read every selected file in the page with FileReader and join "name=content". */
    private static String readInPage(Frame frame, String id) throws Exception {
        js(frame, "window.read = undefined; (async () => { const f = document.getElementById('" + id + "').files; const out = [];"
                + " for (const file of f) out.push(file.name + '=' + await file.text()); window.read = out.join('|'); })(); 0");
        for (int i = 0; i < 100; i++) {
            String value = js(frame, "String(window.read)");
            if (!value.equals("undefined")) return value;
            Thread.sleep(50);
        }
        return "timeout";
    }

    private static InputElement input(Frame frame, String id) {
        Document document = frame.document().orElseThrow();
        return (InputElement) document.findElementById(id).orElseThrow();
    }

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        Files.createDirectories(dir);
        Path a = Files.writeString(dir.resolve("first.txt"), "alpha \u5185\u5bb9", StandardCharsets.UTF_8);
        Path b = Files.writeString(dir.resolve("second.txt"), "beta", StandardCharsets.UTF_8);
        Path c = Files.writeString(dir.resolve("third.txt"), "gamma", StandardCharsets.UTF_8);

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String page = exchange.getRequestURI().getPath().equals("/inner")
                    ? "<!doctype html><input type=file id=inner>"
                    : "<!doctype html><input type=file id=f multiple><input type=text id=t>"
                    + "<script>window.events=[];var f=document.getElementById('f');"
                    + "f.addEventListener('input',()=>events.push('input'));f.addEventListener('change',()=>events.push('change'));</script>"
                    + "<iframe id=frame src='/inner'></iframe>";
            byte[] bytes = page.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(600, 400).build());
        try {
            browser.navigation().loadUrlAndWait(base + "/");
            Frame main = browser.mainFrame().orElseThrow();
            InputElement files = input(main, "f");
            InputElement text = input(main, "t");
            check("file(null) and a null path -> NPE", throwsType(NullPointerException.class, () -> files.file((String[]) null))
                    && throwsType(NullPointerException.class, () -> files.file(a.toString(), null)));
            check("file(\"\") and a blank path -> IAE", throwsType(IllegalArgumentException.class, () -> files.file(""))
                    && throwsType(IllegalArgumentException.class, () -> files.file(a.toString(), "  ")));
            check("file(...), file() and files() on a text input -> IllegalStateException", throwsType(IllegalStateException.class, () -> text.file(a.toString()))
                    && throwsType(IllegalStateException.class, text::file) && throwsType(IllegalStateException.class, text::files));
            check("nothing selected: file() is empty, files() is empty", files.file().isEmpty() && files.files().isEmpty());
            check("rejected calls leave the input empty and fire nothing", js(main, "String(document.getElementById('f').files.length)").equals("0")
                    && js(main, "events.join(',')").isEmpty());

            files.file(a.toString(), b.toString());
            String read = readInPage(main, "f");
            System.out.println("OBSERVED " + read + " events " + js(main, "events.join(',')") + " files() " + files.files());
            check("file(a, b): the page reads both files with their contents", read.equals("first.txt=alpha \u5185\u5bb9|second.txt=beta"));
            check("the page gets input and change, as when a user picks files", js(main, "events.join(',')").equals("input,change"));
            check("files() reads back the full paths in order; file() is the first", List.copyOf(files.files()).equals(List.of(a.toString(), b.toString()))
                    && files.file().equals(a.toString()));
            check("files() is immutable", throwsType(UnsupportedOperationException.class, () -> files.files().add("x")));
            check("the temporary marker attribute is gone", js(main, "String(document.getElementById('f').attributes.length)").equals("3"));

            files.file(c.toString());
            check("a second call replaces the selection", readInPage(main, "f").equals("third.txt=gamma"));

            js(main, "var dt = new DataTransfer(); dt.items.add(new File(['made'], 'made.txt')); document.getElementById('f').files = dt.files; 0");
            check("a file the page script made has no path: files() gives its name", List.copyOf(files.files()).equals(List.of("made.txt")));

            Frame inner = main.children().get(0);
            InputElement innerInput = input(inner, "inner");
            innerInput.file(b.toString());
            check("a file input in a same-origin iframe", readInPage(inner, "inner").equals("second.txt=beta")
                    && innerInput.file().equals(b.toString()));
        } finally {
            browser.close();
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
