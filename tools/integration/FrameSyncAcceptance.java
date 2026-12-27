package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.ObjectClosedException;
import io.vlinx.webview.dom.PointInspection;
import io.vlinx.webview.frame.Frame;
import io.vlinx.webview.js.JsObject;
import io.vlinx.webview.navigation.Navigation;
import io.vlinx.webview.ui.Point;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Frame in its synchronous JxBrowser shape on a page with a named child iframe. */
public final class FrameSyncAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static boolean throwsType(Class<? extends Throwable> type, Runnable action) {
        try { action.run(); return false; } catch (RuntimeException e) { return type.isInstance(e); }
    }

    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String body = switch (path) {
                case "/child" -> "<!doctype html><p id=c>child body</p>";
                case "/other" -> "<!doctype html><p>other page</p>";
                default -> "<!doctype html><body style=\"margin:0\"><p id=p style=\"margin:0;height:30px\">Hello <b>bold</b> world</p>"
                        + "<a id=l href=\"/linked\" style=\"display:block;height:30px\">link</a>"
                        + "<iframe name=kid src=\"/child\" style=\"height:60px\"></iframe></body>";
            };
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        Browser browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(400, 300).build());
        Navigation nav = browser.navigation();
        Frame main;
        try {
            nav.loadUrlAndWait(base + "/page");
            Thread.sleep(300);
            main = browser.mainFrame().orElseThrow();
            check("Frame.browser", main.browser() == browser);
            check("Frame.isMain for the main frame", main.isMain());
            check("Frame.parent of the main frame is empty", main.parent().isEmpty());
            List<Frame> kids = main.children();
            check("Frame.children lists the iframe", kids.size() == 1);
            Frame kid = kids.get(0);
            check("child: isMain false, parent is main", !kid.isMain() && kid.parent().orElseThrow().equals(main));
            check("Frame.name", kid.name().equals("kid") && main.name().isEmpty());
            check("Frame.html is the serialized DOM", main.html().contains("<b>bold</b>") && kid.html().contains("child body"));
            check("Frame.text is the rendered text", main.text().contains("Hello bold world") && kid.text().contains("child body"));
            check("Frame.document", main.document().orElseThrow().findElementById("p").isPresent()
                    && kid.document().orElseThrow().findElementById("c").isPresent());

            Object number = main.executeJavaScript("6 * 7");
            check("executeJavaScript returns the value synchronously (Number -> Double)", Double.valueOf(42).equals(number));
            String fromKid = kid.executeJavaScript("document.getElementById('c').textContent");
            check("executeJavaScript runs in the target frame", "child body".equals(fromKid));
            check("executeJavaScript object -> JsObject", main.executeJavaScript("({a: 1})") instanceof JsObject);
            check("executeJavaScript null/undefined -> null", main.executeJavaScript("undefined") == null);
            check("executeJavaScript empty IAE", throwsType(IllegalArgumentException.class, () -> main.executeJavaScript("")));
            CompletableFuture<Object> viaCallback = new CompletableFuture<>();
            main.executeJavaScript("'cb-' + 1", viaCallback::complete);
            check("executeJavaScript(code, callback) delivers the result", "cb-1".equals(viaCallback.get(5, TimeUnit.SECONDS)));

            check("hasSelection false initially", !main.hasSelection() && main.selectionAsText().isEmpty() && main.selectionAsHtml().isEmpty());
            main.executeJavaScript("const r = document.createRange(); r.selectNodeContents(document.getElementById('p')); getSelection().addRange(r); 1");
            check("Frame.hasSelection", main.hasSelection());
            check("Frame.selectionAsText", main.selectionAsText().equals("Hello bold world"));
            check("Frame.selectionAsHtml", main.selectionAsHtml().equals("Hello <b>bold</b> world"));

            PointInspection onText = main.inspect(Point.of(5, 10));
            check("Frame.inspect(Point) finds the paragraph", onText.node().isPresent());
            PointInspection onLink = main.inspect(10, 45);
            System.out.println("OBSERVED link inspection " + onLink.absoluteLinkUrl());
            check("Frame.inspect(int, int) finds the link", onLink.absoluteLinkUrl().equals(base + "/linked"));

            check("Frame.localStorage / sessionStorage", main.localStorage() != null && main.sessionStorage() != null
                    && main.localStorage().length() >= 0);
            check("Frame.json parses in the frame", main.json().parse("{\"x\":1}") instanceof JsObject);
            check("Frame.renderProcess has a pid", main.renderProcess().pid() > 0);

            kid.loadUrl(base + "/other");
            boolean loaded = false;
            for (int i = 0; i < 100 && !loaded; i++) {
                Thread.sleep(50);
                // while the child navigates its old frame goes away: a child read at that moment is gone (regression 90)
                loaded = main.children().stream().anyMatch(f -> {
                    try { return f.text().contains("other page"); } catch (IllegalStateException replaced) { return false; }
                });
            }
            check("Frame.loadUrl loads into that frame only", loaded && main.text().contains("Hello bold world"));

            CompletableFuture<Boolean> onEventThread = new CompletableFuture<>();
            browser.on(io.vlinx.webview.browser.event.TitleChanged.class, e -> {
                try { main.executeJavaScript("1"); onEventThread.complete(false); }
                catch (IllegalStateException ex) { onEventThread.complete(true); }
            });
            main.executeJavaScript("document.title = 't'; 1");
            check("synchronous executeJavaScript refuses the event thread", onEventThread.get(10, TimeUnit.SECONDS));
        } finally {
            browser.close();
            server.stop(0);
        }
        Frame closedFrame = main;
        check("after close -> ObjectClosedException", throwsType(ObjectClosedException.class, () -> closedFrame.executeJavaScript("1")));
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
