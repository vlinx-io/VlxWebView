package io.vlinx.webview.integration;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.dom.Document;
import io.vlinx.webview.dom.event.EventParams;
import io.vlinx.webview.dom.event.EventType;
import io.vlinx.webview.dom.event.TouchEventParams;
import io.vlinx.webview.dom.event.UiEventModifierParams;
import io.vlinx.webview.ui.KeyModifiers;
import io.vlinx.webview.ui.Point;
import io.vlinx.webview.ui.TouchPoint;
import java.util.List;

/** TouchEventParams getters, and the same values arriving in a page through a dispatched touch event. */
public final class TouchParamsAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    public static void main(String[] args) throws Exception {
        TouchPoint a = TouchPoint.newBuilder(1, Point.of(10, 20), TouchPoint.State.PRESSED).positionInWidget(Point.of(10, 20)).build();
        TouchPoint b = TouchPoint.newBuilder(2, Point.of(30, 40), TouchPoint.State.PRESSED).positionInWidget(Point.of(30, 40)).build();
        TouchEventParams params = TouchEventParams.newBuilder(List.of(a, b))
                .uiEventModifierParams(UiEventModifierParams.newBuilder()
                        .eventParams(EventParams.newBuilder().bubbles(true).cancelable(true).build())
                        .keyModifiers(KeyModifiers.newBuilder().shiftDown(true).build()).build())
                .changedTouches(List.of(a)).targetTouches(List.of(b)).build();
        check("isBubbles / isCancelable", params.isBubbles() && params.isCancelable());
        check("isTrusted is false for an event built in Java", !params.isTrusted());
        check("keyModifiers", params.keyModifiers().isShiftDown() && !params.keyModifiers().isControlDown());
        check("touches / changedTouches / targetTouches", params.touches().equals(List.of(a, b))
                && params.changedTouches().equals(List.of(a)) && params.targetTouches().equals(List.of(b)));
        TouchEventParams defaults = TouchEventParams.newBuilder(List.of(a)).build();
        check("changedTouches / targetTouches default to touches; bubbles / cancelable default to false",
                defaults.changedTouches().equals(List.of(a)) && defaults.targetTouches().equals(List.of(a))
                        && !defaults.isBubbles() && !defaults.isCancelable());

        Browser browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(400, 300).build());
        try {
            browser.navigation().loadUrlAndWait("data:text/html,<div id=t style='width:200px;height:100px'></div><script>"
                    + "document.getElementById('t').addEventListener('touchstart', e => { window.got = [e.bubbles, e.cancelable, e.isTrusted, e.shiftKey,"
                    + " e.touches.length, e.changedTouches.length, e.targetTouches.length, e.touches[0].clientX, e.touches[1].clientY].join(); });</script>");
            var frame = browser.mainFrame().orElseThrow();
            Document document = frame.document().orElseThrow();
            var element = document.findElementById("t").orElseThrow();
            element.dispatch(document.createTouchEvent(EventType.of("touchstart"), params));
            Object got = frame.executeJavaScript("String(window.got)");
            System.out.println("OBSERVED in page " + got);
            check("dispatched into a page, the values arrive as given (isTrusted false)", "true,true,false,true,2,1,1,10,40".equals(got));
        } finally {
            browser.close();
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
