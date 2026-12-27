package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.dom.Element;
import io.vlinx.webview.frame.Frame;
import io.vlinx.webview.ui.Rect;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

/**
 * Element.boundingClientRect (own document viewport) and boundingClientRectInViewport (main viewport) with known geometry:
 * a scrolled main page, a same-origin iframe with a border and padding, a hidden element, and a cross-origin iframe.
 */
public final class ElementRectAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static Element byId(Frame frame, String id) {
        return frame.document().orElseThrow().findElementById(id).orElseThrow();
    }

    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            int port = server.getAddress().getPort();
            String page = switch (exchange.getRequestURI().getPath()) {
                case "/inner" -> "<!doctype html><body style='margin:0'><div id=inner style='position:absolute;left:10px;top:15px;width:40px;height:25px;background:#0f0'></div>";
                case "/other" -> "<!doctype html><body style='margin:0'><div id=far style='position:absolute;left:3px;top:4px;width:5px;height:6px'></div>";
                default -> "<!doctype html><body style='margin:0;height:3000px'>"
                        + "<div id=box style='position:absolute;left:30px;top:40px;width:50px;height:20px;background:#f00'></div>"
                        + "<div id=hidden style='display:none;width:10px;height:10px'></div>"
                        + "<iframe id=f src='/inner' style='position:absolute;left:100px;top:120px;width:200px;height:150px;border:5px solid #000;padding:7px'></iframe>"
                        + "<iframe id=x src='http://localhost:" + port + "/other' style='position:absolute;left:400px;top:120px;width:100px;height:100px;border:0'></iframe>";
            };
            byte[] bytes = page.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        Browser browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(800, 600).build());
        try {
            browser.navigation().loadUrlAndWait(base + "/");
            Frame main = browser.mainFrame().orElseThrow();
            Element box = byId(main, "box");
            check("main frame: boundingClientRect is the viewport rect", box.boundingClientRect().equals(Rect.of(30, 40, 50, 20)));
            check("main frame: boundingClientRectInViewport is the same", box.boundingClientRectInViewport().equals(Rect.of(30, 40, 50, 20)));
            check("display:none: an empty rect", byId(main, "hidden").boundingClientRect().equals(Rect.empty()));

            main.executeJavaScript("window.scrollTo(0, 50); 0");
            Thread.sleep(200);
            check("scrolling the main page moves the main-frame rect", box.boundingClientRect().equals(Rect.of(30, -10, 50, 20)));

            Frame inner = main.children().stream().filter(f -> f.url().endsWith("/inner")).findFirst().orElseThrow();
            Element innerBox = byId(inner, "inner");
            Rect own = innerBox.boundingClientRect();
            Rect inViewport = innerBox.boundingClientRectInViewport();
            System.out.println("OBSERVED iframe element: own " + own + " in main viewport " + inViewport);
            check("iframe element: boundingClientRect is relative to the iframe's own viewport", own.equals(Rect.of(10, 15, 40, 25)));
            check("iframe element: boundingClientRectInViewport adds the iframe position, border and padding and the main scroll",
                    inViewport.equals(Rect.of(100 + 5 + 7 + 10, 120 - 50 + 5 + 7 + 15, 40, 25)));
            check("the temporary marker attribute is gone", !innerBox.hasAttribute("data-vlx-rect-target"));

            Frame other = main.children().stream().filter(f -> f.url().contains("/other")).findFirst().orElse(null);
            if (other != null && other.document().isPresent()) {
                Element far = byId(other, "far");
                check("cross-origin iframe: boundingClientRect still works", far.boundingClientRect().equals(Rect.of(3, 4, 5, 6)));
                boolean refused;
                try {
                    far.boundingClientRectInViewport();
                    refused = false;
                } catch (IllegalStateException expected) {
                    refused = true;
                }
                check("cross-origin iframe: boundingClientRectInViewport is refused", refused);
            } else {
                System.out.println("OBSERVED cross-origin frame document not reachable here; those two checks are skipped");
            }
        } finally {
            browser.close();
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
