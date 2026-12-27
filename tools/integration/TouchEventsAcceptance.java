package io.vlinx.webview.integration;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.ui.KeyModifiers;
import io.vlinx.webview.ui.Point;
import io.vlinx.webview.ui.TouchPoint;
import io.vlinx.webview.ui.event.TouchCanceled;
import io.vlinx.webview.ui.event.TouchEnded;
import io.vlinx.webview.ui.event.TouchEvent;
import io.vlinx.webview.ui.event.TouchMoved;
import io.vlinx.webview.ui.event.TouchStarted;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** TouchPoint and the four touch events: builders, getters, and the typed dispatch overloads on a real page. */
public final class TouchEventsAcceptance {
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

    private static String waitLog(String marker) throws Exception {
        for (int i = 0; i < 60; i++) {
            String log = String.valueOf(js("log.join(' ')"));
            if (log.contains(marker)) return log;
            Thread.sleep(50);
        }
        return String.valueOf(js("log.join(' ')"));
    }

    /** Builder setters return the builder; getters return what was set; defaults follow touches. */
    private static void values() {
        Point a = Point.of(10, 20), b = Point.of(30, 40), screen = Point.of(500, 600);
        TouchPoint.Builder builder = TouchPoint.newBuilder(3, a, TouchPoint.State.PRESSED);
        check("TouchPoint.Builder setters return it", builder.positionInWidget(b) == builder && builder.radiusX(1.5f) == builder
                && builder.radiusY(2.5f) == builder && builder.rotationAngle(30f) == builder && builder.force(0.5f) == builder);
        TouchPoint point = builder.build();
        check("TouchPoint.id", point.id() == 3);
        check("TouchPoint.positionInWidget set by the builder", point.positionInWidget().equals(b));
        check("TouchPoint.positionInScreen is the newBuilder position", point.positionInScreen().equals(a));
        check("TouchPoint.radiusX / radiusY", point.radiusX() == 1.5 && point.radiusY() == 2.5);
        check("TouchPoint.rotationAngle", point.rotationAngle() == 30.0);
        check("TouchPoint.force", point.force() == 0.5);
        TouchPoint plain = TouchPoint.newBuilder(1, screen, TouchPoint.State.PRESSED).build();
        // 9.5.0 (checked against the jar): the newBuilder point is the screen position, the widget position starts empty
        check("TouchPoint defaults: screen position from newBuilder, empty widget position, zero radius/angle/force",
                plain.positionInScreen().equals(screen) && plain.positionInWidget().equals(Point.empty()) && plain.radiusX() == 0 && plain.radiusY() == 0
                        && plain.rotationAngle() == 0 && plain.force() == 0);

        List<TouchPoint> all = List.of(point, plain), one = List.of(point);
        KeyModifiers shift = KeyModifiers.newBuilder().shiftDown(true).build();
        TouchStarted.Builder sb = TouchStarted.newBuilder(all);
        check("TouchStarted.Builder setters return it", sb.changedTouches(one) == sb && sb.targetTouches(one) == sb && sb.keyModifiers(shift) == sb);
        TouchStarted s = sb.build();
        check("TouchStarted getters", s.touches().equals(all) && s.changedTouches().equals(one) && s.targetTouches().equals(one)
                && s.keyModifiers().isShiftDown());
        TouchMoved.Builder mb = TouchMoved.newBuilder(all);
        check("TouchMoved.Builder setters return it", mb.changedTouches(one) == mb && mb.targetTouches(one) == mb && mb.keyModifiers(shift) == mb);
        TouchMoved m = mb.build();
        check("TouchMoved getters", m.touches().equals(all) && m.changedTouches().equals(one) && m.targetTouches().equals(one)
                && m.keyModifiers().isShiftDown());
        TouchEnded.Builder eb = TouchEnded.newBuilder(all);
        check("TouchEnded.Builder setters return it", eb.changedTouches(one) == eb && eb.targetTouches(one) == eb && eb.keyModifiers(shift) == eb);
        TouchEnded e = eb.build();
        check("TouchEnded getters", e.touches().equals(all) && e.changedTouches().equals(one) && e.targetTouches().equals(one)
                && e.keyModifiers().isShiftDown());
        TouchCanceled.Builder cb = TouchCanceled.newBuilder(all);
        check("TouchCanceled.Builder setters return it", cb.changedTouches(one) == cb && cb.targetTouches(one) == cb && cb.keyModifiers(shift) == cb);
        TouchCanceled c = cb.build();
        check("TouchCanceled getters", c.touches().equals(all) && c.changedTouches().equals(one) && c.targetTouches().equals(one)
                && c.keyModifiers().isShiftDown());
        TouchEvent asEvent = TouchStarted.newBuilder(all).build();
        check("TouchEvent defaults: changed and target touches follow touches, no modifiers",
                asEvent.changedTouches().equals(all) && asEvent.targetTouches().equals(all) && asEvent.touches().equals(all)
                        && !asEvent.keyModifiers().isShiftDown());
    }

    public static void main(String[] args) throws Exception {
        values();
        Path page = Files.createDirectories(Path.of(System.getProperty("user.home"), "Temp", "vlx-webview-touch-events"))
                .resolve("page.html");
        Files.writeString(page, "<!doctype html><meta charset=utf-8><body style=\"margin:0;height:600px;touch-action:none\"><script>window.log=[];"
                + "for (const t of ['touchstart','touchmove','touchend','touchcancel']) addEventListener(t, e => {"
                + " const p = e.changedTouches[0]; log.push(e.type + ':' + Math.round(p.clientX) + ',' + Math.round(p.clientY) + ':' + e.touches.length"
                + " + ':' + e.shiftKey + ':' + e.isTrusted); }, {passive:false});</script></body>");
        CompletableFuture<Void> loaded = new CompletableFuture<>();
        browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url(page.toUri().toString()).size(400, 300)
                .listener(event -> { if (event instanceof BrowserEvent.LoadFinished) loaded.complete(null); })
                .build());
        try {
            loaded.get(30, TimeUnit.SECONDS);
            KeyModifiers shift = KeyModifiers.newBuilder().shiftDown(true).build();
            TouchPoint down = TouchPoint.newBuilder(1, Point.of(100, 120), TouchPoint.State.PRESSED).positionInWidget(Point.of(100, 120)).build();
            browser.dispatch(TouchStarted.newBuilder(List.of(down)).keyModifiers(shift).build()).get(5, TimeUnit.SECONDS);
            String log = waitLog("touchstart");
            System.out.println("OBSERVED start " + log);
            check("dispatch(TouchStarted) -> trusted touchstart at the point with shift", log.contains("touchstart:100,120:1:true:true"));
            TouchPoint moved = TouchPoint.newBuilder(1, Point.of(160, 170), TouchPoint.State.MOVED).positionInWidget(Point.of(160, 170)).build();
            browser.dispatch(TouchMoved.newBuilder(List.of(moved)).build()).get(5, TimeUnit.SECONDS);
            log = waitLog("touchmove");
            check("dispatch(TouchMoved) -> touchmove at the new point", log.contains("touchmove:160,170:1:false:true"));
            TouchPoint up = TouchPoint.newBuilder(1, Point.of(160, 170), TouchPoint.State.RELEASED).positionInWidget(Point.of(160, 170)).build();
            browser.dispatch(TouchEnded.newBuilder(List.of()).changedTouches(List.of(up)).build()).get(5, TimeUnit.SECONDS);
            log = waitLog("touchend");
            check("dispatch(TouchEnded) -> touchend with no touches left", log.contains("touchend:160,170:0:false:true"));
            js("log.length = 0; 1");
            browser.dispatch(TouchStarted.newBuilder(List.of(down)).build()).get(5, TimeUnit.SECONDS);
            TouchPoint gone = TouchPoint.newBuilder(1, Point.of(100, 120), TouchPoint.State.CANCELLED).positionInWidget(Point.of(100, 120)).build();
            browser.dispatch(TouchCanceled.newBuilder(List.of()).changedTouches(List.of(gone)).build()).get(5, TimeUnit.SECONDS);
            log = waitLog("touchcancel");
            System.out.println("OBSERVED " + log);
            check("dispatch(TouchCanceled) -> touchcancel", log.contains("touchcancel:100,120:0:false:true"));
        } finally {
            browser.close();
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
