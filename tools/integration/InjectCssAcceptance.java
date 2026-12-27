package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.browser.callback.InjectCssCallback;
import io.vlinx.webview.frame.Frame;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

/**
 * InjectCssCallback: asked for every new document of every frame with that frame; inject(css) adds styles that only
 * fill properties the page does not set (the page's own rules win), in that document only; proceed() and a throwing
 * callback inject nothing; removed, nothing is injected. inject(null) NPE, inject(blank) IAE.
 */
public final class InjectCssAcceptance {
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
            Thread.sleep(50);
        }
        return condition.getAsBoolean();
    }

    private static String js(Frame frame, String script) {
        Object value = frame.executeJavaScript(script);
        return String.valueOf(value);
    }

    private static final String STYLES = "(function(){var p=getComputedStyle(document.getElementById('a'));var d=document.getElementById('b');"
            + "return p.color+'|'+p.backgroundColor+'|'+(d?getComputedStyle(d).color:'-');})()";

    private static final String INJECTED = "p { color: rgb(0, 0, 255); background-color: rgb(0, 255, 0); } div { color: rgb(0, 0, 255); }";

    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String html = path.equals("/child") ? "<!doctype html><p id=a>child</p>"
                    : "<!doctype html><style>p { color: rgb(255, 0, 0); }</style><p id=a>page</p><div id=b>div</div>"
                      + "<iframe name=kid src='/child'></iframe>";
            byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        String page = "http://127.0.0.1:" + server.getAddress().getPort() + "/page";
        Browser browser = Browser.launch(BrowserOptions.builder().hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(400, 300).build());
        try {
            check("Response.inject(null) -> NPE, inject(blank) -> IAE, proceed() injects nothing",
                    throwsType(NullPointerException.class, () -> InjectCssCallback.Response.inject(null))
                            && throwsType(IllegalArgumentException.class, () -> InjectCssCallback.Response.inject("  "))
                            && InjectCssCallback.Response.proceed().css().isEmpty());

            List<Frame> asked = new CopyOnWriteArrayList<>();
            browser.set(InjectCssCallback.class, params -> {
                asked.add(params.frame());
                return params.frame().isMainFrame() ? InjectCssCallback.Response.inject(INJECTED) : InjectCssCallback.Response.proceed();
            });
            browser.navigation().loadUrlAndWait(page);
            Frame main = browser.mainFrame().orElseThrow();
            check("asked for the main frame's new document with that frame", waitFor(() -> asked.contains(main), 5000));
            Frame child = waitFor(() -> !main.children().isEmpty(), 5000) ? main.children().get(0) : null;
            check("asked for the child frame too, with a frame that is not the main frame",
                    child != null && waitFor(() -> asked.stream().anyMatch(f -> !f.isMainFrame()), 5000));

            String mainStyles = js(main, STYLES);
            String childStyles = js(child, STYLES);
            System.out.println("OBSERVED main p color|background|div color: " + mainStyles + "; child: " + childStyles);
            check("the page's own rule wins (p stays red); properties the page leaves unset are filled (p background green, div blue)",
                    mainStyles.equals("rgb(255, 0, 0)|rgb(0, 255, 0)|rgb(0, 0, 255)"));
            check("proceed() for the child frame: nothing injected there", childStyles.equals("rgb(0, 0, 0)|rgba(0, 0, 0, 0)|-"));

            int before = asked.size();
            browser.navigation().loadUrlAndWait(page + "?again");
            check("asked again for the next document, and injected there", waitFor(() -> asked.size() > before, 5000)
                    && js(browser.mainFrame().orElseThrow(), STYLES).equals("rgb(255, 0, 0)|rgb(0, 255, 0)|rgb(0, 0, 255)"));

            browser.set(InjectCssCallback.class, params -> { throw new IllegalStateException("boom"); });
            browser.navigation().loadUrlAndWait(page + "?thrown");
            check("a throwing callback injects nothing", js(browser.mainFrame().orElseThrow(), STYLES).equals("rgb(255, 0, 0)|rgba(0, 0, 0, 0)|rgb(0, 0, 0)"));

            browser.remove(InjectCssCallback.class);
            browser.navigation().loadUrlAndWait(page + "?removed");
            check("removed: nothing injected", js(browser.mainFrame().orElseThrow(), STYLES).equals("rgb(255, 0, 0)|rgba(0, 0, 0, 0)|rgb(0, 0, 0)"));
        } finally {
            browser.close();
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
