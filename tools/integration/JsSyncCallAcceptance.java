package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.frame.Frame;
import io.vlinx.webview.js.JsAccessible;
import io.vlinx.webview.js.JsFunctionCallback;
import io.vlinx.webview.js.JsObject;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The page calls Java synchronously (as JxBrowser 9.5.0): a proxied Java object's methods return their value
 * directly (numbers, strings, null, another Java object as a proxy), a Java exception is thrown in the page
 * synchronously; a JsFunctionCallback put into the page is a function the page calls directly, getting invoke()'s
 * value, and its arguments arrive as Java values (page objects as JsObject). Works on a page whose CSP forbids
 * connections (connect-src 'none') and on a data: page (opaque origin).
 */
public final class JsSyncCallAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    @JsAccessible
    public static final class Calc {
        public int add(int a, int b) {
            return a + b;
        }

        public String hello(String name) {
            return "hello " + name;
        }

        public Calc self() {
            return this;
        }

        public Object nothing() {
            return null;
        }

        public void fail() {
            throw new IllegalStateException("boom from Java");
        }

        public boolean same(Object value) {
            return value == lastCallback;
        }
    }

    private static Object lastCallback;

    private static String js(Frame frame, String code) {
        return String.valueOf((Object) frame.executeJavaScript(code));
    }

    private static void scenario(Browser browser, String label) throws Exception {
        Frame frame = browser.mainFrame().orElseThrow();
        JsObject window = browser.window().get(10, TimeUnit.SECONDS);
        window.putProperty("calc", new Calc());
        AtomicReference<Object> firstArgument = new AtomicReference<>();
        JsFunctionCallback callback = arguments -> {
            if (arguments.length > 0) firstArgument.set(arguments[0]);
            if (arguments.length > 0 && "throw".equals(arguments[0])) throw new IllegalArgumentException("callback says no");
            return "got " + arguments.length + ":" + (arguments.length > 0 ? arguments[0] : "");
        };
        lastCallback = callback;
        window.putProperty("cb", callback);

        check(label + ": a Java method returns its value directly (2+3 -> number 5)",
                js(frame, "var v = calc.add(2, 3); typeof v + ':' + v").equals("number:5"));
        check(label + ": strings come back as strings", js(frame, "calc.hello('page')").equals("hello page"));
        check(label + ": the call finishes before the next statement runs",
                js(frame, "var r = []; r.push(calc.add(1, 2)); r.push('after'); r.join(',')").equals("3,after"));
        check(label + ": a returned Java object is a proxy usable at once", js(frame, "String(calc.self().add(4, 4))").equals("8"));
        check(label + ": null comes back as null", js(frame, "String(calc.nothing() === null)").equals("true"));
        String thrown = js(frame, "try { calc.fail(); 'no' } catch (e) { 'caught:' + (e && e.message || e) }");
        System.out.println("OBSERVED " + label + " exception: " + thrown);
        check(label + ": a Java exception is thrown in the page synchronously, with its message",
                thrown.startsWith("caught:") && thrown.contains("boom from Java"));

        check(label + ": a JsFunctionCallback is a function in the page", js(frame, "typeof cb").equals("function"));
        check(label + ": calling it returns invoke()'s value directly", js(frame, "cb('a', 2)").equals("got 2:a"));
        js(frame, "String(cb({x: 1}))");
        check(label + ": a page object argument arrives as a JsObject", firstArgument.get() instanceof JsObject);
        String rejected = js(frame, "try { cb('throw'); 'no' } catch (e) { 'caught:' + (e && e.message || e) }");
        check(label + ": the callback's exception is thrown in the page", rejected.contains("callback says no"));
        check(label + ": the function handed back to Java is the same callback object", js(frame, "String(calc.same(cb))").equals("true"));
    }

    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] body = "<!doctype html><title>csp</title><p>strict".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.getResponseHeaders().add("Content-Security-Policy", "default-src 'none'; connect-src 'none'");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        Browser browser = Browser.launch(BrowserOptions.builder().hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(300, 200).build());
        try {
            browser.navigation().loadUrlAndWait("http://127.0.0.1:" + server.getAddress().getPort() + "/");
            String blocked = js(browser.mainFrame().orElseThrow(), "try { var x = new XMLHttpRequest(); x.open('GET', '/other', false); x.send(); 'sent' } catch (e) { 'blocked' }");
            check("the CSP page really forbids the page's own connections", blocked.equals("blocked"));
            scenario(browser, "CSP page");
            browser.navigation().loadUrlAndWait("data:text/html,<p>data");
            scenario(browser, "data: page");
        } finally {
            browser.close();
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
