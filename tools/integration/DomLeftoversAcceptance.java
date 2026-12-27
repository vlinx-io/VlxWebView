package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.ObjectClosedException;
import io.vlinx.webview.dom.Document;
import io.vlinx.webview.dom.Element;
import io.vlinx.webview.dom.FrameElement;
import io.vlinx.webview.dom.ImageElement;
import io.vlinx.webview.dom.Node;
import io.vlinx.webview.dom.XPathResult;
import io.vlinx.webview.dom.XPathResultType;
import io.vlinx.webview.dom.event.CustomEventParams;
import io.vlinx.webview.dom.event.Event;
import io.vlinx.webview.dom.event.EventParams;
import io.vlinx.webview.dom.event.EventType;
import io.vlinx.webview.dom.event.KeyEventParams;
import io.vlinx.webview.dom.event.MouseEvent;
import io.vlinx.webview.dom.event.MouseEventParams;
import io.vlinx.webview.dom.event.TouchEvent;
import io.vlinx.webview.dom.event.UiEventModifierParams;
import io.vlinx.webview.dom.event.WheelEvent;
import io.vlinx.webview.dom.event.WheelEventParams;
import io.vlinx.webview.frame.Frame;
import io.vlinx.webview.navigation.Navigation;
import io.vlinx.webview.ui.KeyModifiers;
import io.vlinx.webview.ui.Point;
import io.vlinx.webview.ui.TouchPoint;
import io.vlinx.webview.ui.event.TouchEnded;
import io.vlinx.webview.ui.event.TouchStarted;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;

/** Document event factories, frame(), scrollIntoView, contentDocument, image contents, evaluate, close, DOM TouchEvent lists. */
public final class DomLeftoversAcceptance {
    private static int checks;
    private static Browser browser;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static Object js(String code) throws Exception {
        return browser.executeJavaScript(code).get(20, TimeUnit.SECONDS);
    }

    private static boolean throwsType(Class<? extends Throwable> type, Runnable action) {
        try { action.run(); return false; } catch (RuntimeException e) { return type.isInstance(e); }
    }

    public static void main(String[] args) throws Exception {
        BufferedImage image = new BufferedImage(2, 1, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, 0xFFFF0000);
        image.setRGB(1, 0, 0xFF0000FF);
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageIO.write(image, "png", png);
        byte[] pngBytes = png.toByteArray();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        HttpServer other = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String[] otherBase = new String[1];
        for (HttpServer s : List.of(server, other)) {
            s.createContext("/", exchange -> {
                String path = exchange.getRequestURI().getPath();
                byte[] bytes;
                String type = "text/html; charset=utf-8";
                if (path.equals("/img.png")) {
                    bytes = pngBytes;
                    type = "image/png";
                } else if (path.equals("/child")) {
                    bytes = "<!doctype html><p id=inner>inner text</p>".getBytes(StandardCharsets.UTF_8);
                } else {
                    bytes = ("<!doctype html><body style=\"margin:0\"><div id=t style=\"height:40px\">target</div>"
                            + "<img id=img src=\"/img.png\"><iframe id=same src=\"/child\"></iframe>"
                            + "<iframe id=cross src=\"" + otherBase[0] + "/child\"></iframe>"
                            + "<div style=\"height:3000px\"></div><div id=far style=\"height:50px\">far</div>"
                            + "<div style=\"height:3000px\"></div><script>window.seen = [];"
                            + "const t = document.getElementById('t');"
                            + "for (const ty of ['plain','custom','mousedown','wheel','keydown','keyup','keypress']) t.addEventListener(ty, e => seen.push(ty + '|' + e.bubbles + '|' + e.cancelable"
                            + " + '|' + (e.detail && e.detail.v || '') + '|' + (e.clientX ?? '') + ',' + (e.clientY ?? '') + '|' + (e.button ?? '') + '|' + (e.deltaY ?? '')"
                            + " + '|' + (e.code ?? '') + '|' + (e.key ?? '') + '|' + (e.shiftKey ?? '')));</script></body>").getBytes(StandardCharsets.UTF_8);
                }
                exchange.getResponseHeaders().add("Content-Type", type);
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
                exchange.close();
            });
            s.start();
        }
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        otherBase[0] = "http://localhost:" + other.getAddress().getPort();

        browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(400, 300).build());
        Navigation nav = browser.navigation();
        try {
            nav.loadUrlAndWait(base + "/page");
            Thread.sleep(500);
            Frame main = browser.mainFrame().orElseThrow();
            Document document = main.document().orElseThrow();
            Element target = document.findElementById("t").orElseThrow();

            check("Document.frame of the main document is the main frame", document.frame().equals(main));

            // Event factories + dispatch: the page sees what was built.
            KeyModifiers shift = KeyModifiers.newBuilder().shiftDown(true).build();
            UiEventModifierParams mods = UiEventModifierParams.newBuilder()
                    .eventParams(EventParams.newBuilder().bubbles(true).cancelable(true).build()).keyModifiers(shift).build();
            target.dispatch(document.createEvent(EventType.of("plain"), EventParams.newBuilder().bubbles(true).cancelable(false).build()));
            target.dispatch(document.createCustomEvent(EventType.of("custom"),
                    CustomEventParams.newBuilder(document).detail(java.util.Map.of("v", "payload")).build()));
            target.dispatch(document.createMouseEvent(EventType.of("mousedown"), MouseEventParams.newBuilder()
                    .uiEventModifierParams(mods).clientLocation(Point.of(11, 22)).button(MouseEvent.Button.MIDDLE).build()));
            target.dispatch(document.createWheelEvent(EventType.of("wheel"), WheelEventParams.newBuilder().deltaY(-30)
                    .deltaMode(WheelEvent.DeltaMode.PIXEL).build()));
            KeyEventParams key = KeyEventParams.newBuilder().uiEventModifierParams(mods).code("KeyQ").character("Q").build();
            target.dispatch(document.createKeyDownEvent(key));
            target.dispatch(document.createKeyUpEvent(key));
            target.dispatch(document.createKeyPressEvent(key));
            String seen = String.valueOf(js("seen.join(' ; ')"));
            System.out.println("OBSERVED " + seen);
            check("createEvent(type, params) -> plain event with bubbles/cancelable", seen.contains("plain|true|false|"));
            check("createCustomEvent carries detail", seen.contains("custom|") && seen.contains("|payload|"));
            check("createMouseEvent carries client location, button and modifiers",
                    seen.matches(".*mousedown\\|true\\|true\\|\\|11,22\\|1\\|.*\\|true.*"));
            check("createWheelEvent carries deltaY", seen.contains("|-30|"));
            check("createKeyDownEvent / createKeyUpEvent / createKeyPressEvent carry code and key",
                    seen.contains("keydown|true|true||") && seen.contains("|KeyQ|Q|true") && seen.contains("keyup|") && seen.contains("keypress|"));

            // scrollIntoView.
            Element far = document.findElementById("far").orElseThrow();
            far.scrollIntoView(Element.AlignTo.TOP);
            Thread.sleep(200);
            Object top = js("Math.round(document.getElementById('far').getBoundingClientRect().top)");
            far.scrollIntoView(Element.AlignTo.BOTTOM);
            Thread.sleep(200);
            Object bottom = js("Math.round(innerHeight - document.getElementById('far').getBoundingClientRect().bottom)");
            System.out.println("OBSERVED scroll top=" + top + " bottomGap=" + bottom);
            check("scrollIntoView(TOP) puts the element at the top", Double.valueOf(0).equals(top));
            check("scrollIntoView(BOTTOM) puts the element at the bottom", Double.valueOf(0).equals(bottom));

            // contentDocument and frame() of a child document.
            FrameElement same = (FrameElement) document.findElementById("same").orElseThrow();
            FrameElement cross = (FrameElement) document.findElementById("cross").orElseThrow();
            Document inner = same.contentDocument().orElse(null);
            check("contentDocument of a same-origin iframe", inner != null
                    && inner.findElementById("inner").map(Element::textContent).orElse("").equals("inner text"));
            check("contentDocument of a cross-origin iframe is empty", cross.contentDocument().isEmpty());
            Frame innerFrame = inner.frame();
            check("Document.frame of the child document is the child frame", !innerFrame.isMainFrame()
                    && browser.frames().contains(innerFrame)
                    && String.valueOf(innerFrame.executeJavaScriptAsync("location.pathname").get(5, TimeUnit.SECONDS)).equals("/child"));
            Node innerP = inner.findElementById("inner").orElseThrow();
            check("Node.document of a node in the child document", innerP.document().equals(inner));
            check("Node.document of a main-document node", target.document().equals(document));

            // ImageElement.contents -> Bitmap.
            ImageElement img = (ImageElement) document.findElementById("img").orElseThrow();
            io.vlinx.webview.ui.Bitmap bitmap = img.contents();
            byte[] px = bitmap.pixels();
            System.out.println("OBSERVED bitmap " + bitmap.size() + " bytes=" + px.length + " first=" + (px[0] & 0xff) + "," + (px[1] & 0xff) + "," + (px[2] & 0xff) + "," + (px[3] & 0xff));
            check("ImageElement.contents / Bitmap.size is the natural size", bitmap.size().width() == 2 && bitmap.size().height() == 1);
            check("Bitmap.pixels are BGRA: red then blue", px.length == 8
                    && (px[0] & 0xff) == 0 && (px[1] & 0xff) == 0 && (px[2] & 0xff) == 255 && (px[3] & 0xff) == 255
                    && (px[4] & 0xff) == 255 && (px[5] & 0xff) == 0 && (px[6] & 0xff) == 0 && (px[7] & 0xff) == 255);

            // evaluate.
            XPathResult count = document.evaluate("count(//div)");
            System.out.println("OBSERVED count " + count.type() + " " + (count.isNumber() ? count.asNumber() : -1));
            check("Node.evaluate(expression) picks the natural type", count.isNumber() && count.asNumber() == 4);
            XPathResult asString = target.evaluate("string(.)", XPathResultType.STRING);
            check("Node.evaluate(expression, type) relative to the node", asString.isString() && asString.asString().equals("target"));

            // close.
            Element closing = document.findElementById("t").orElseThrow();
            closing.close();
            closing.close();
            check("Node.close: later calls throw ObjectClosedException, close twice is fine",
                    throwsType(ObjectClosedException.class, closing::textContent));
            check("closed node can be found again", document.findElementById("t").orElseThrow().textContent().equals("target"));

            // DOM TouchEvent from real engine touches.
            BlockingQueue<Event> touches = new LinkedBlockingQueue<>();
            document.documentElement().orElseThrow().addEventListener(EventType.of("touchstart"), touches::add, false);
            document.documentElement().orElseThrow().addEventListener(EventType.of("touchend"), touches::add, false);
            js("scrollTo(0, 0); 1");
            Thread.sleep(200);
            TouchPoint a = TouchPoint.newBuilder(1, Point.of(30, 15), TouchPoint.State.PRESSED).positionInWidget(Point.of(30, 15)).build();
            TouchPoint b = TouchPoint.newBuilder(2, Point.of(60, 15), TouchPoint.State.PRESSED).positionInWidget(Point.of(60, 15)).build();
            browser.dispatch(TouchStarted.newBuilder(List.of(a)).build()).get(5, TimeUnit.SECONDS);
            browser.dispatch(TouchStarted.newBuilder(List.of(a, b)).changedTouches(List.of(b)).build()).get(5, TimeUnit.SECONDS);
            TouchPoint up = TouchPoint.newBuilder(2, Point.of(60, 15), TouchPoint.State.RELEASED).positionInWidget(Point.of(60, 15)).build();
            browser.dispatch(TouchEnded.newBuilder(List.of(a)).changedTouches(List.of(up)).build()).get(5, TimeUnit.SECONDS);
            Event first = touches.poll(10, TimeUnit.SECONDS), second = touches.poll(10, TimeUnit.SECONDS), third = touches.poll(10, TimeUnit.SECONDS);
            System.out.println("OBSERVED touch events " + first + " / " + second + " / " + third);
            check("DOM TouchEvent arrives from engine touches", first instanceof TouchEvent && second instanceof TouchEvent && third instanceof TouchEvent);
            TouchEvent t2 = (TouchEvent) second, t3 = (TouchEvent) third;
            check("TouchEvent.touches: both fingers down on the second touchstart", t2.touches().size() == 2);
            check("TouchEvent.changedTouches: only the new finger", t2.changedTouches().size() == 1
                    && t2.changedTouches().get(0).positionInWidget().equals(Point.of(60, 15)));
            check("TouchEvent.targetTouches: fingers that started on the target", t2.targetTouches().size() == 2);
            check("touchend: lifted finger only in changedTouches", t3.touches().size() == 1 && t3.changedTouches().size() == 1
                    && t3.changedTouches().get(0).positionInWidget().equals(Point.of(60, 15)));
        } finally {
            browser.close();
            server.stop(0);
            other.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
