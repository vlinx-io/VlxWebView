package io.vlinx.webview.integration;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.KeyEventKind;
import io.vlinx.webview.MouseButton;
import io.vlinx.webview.NativeKeyCodes;
import io.vlinx.webview.dom.Document;
import io.vlinx.webview.dom.DomKeyCode;
import io.vlinx.webview.dom.Element;
import io.vlinx.webview.dom.event.Event;
import io.vlinx.webview.dom.event.EventParams;
import io.vlinx.webview.dom.event.EventType;
import io.vlinx.webview.dom.event.KeyEvent;
import io.vlinx.webview.dom.event.KeyEventParams;
import io.vlinx.webview.dom.event.MouseEvent;
import io.vlinx.webview.dom.event.MouseEventParams;
import io.vlinx.webview.dom.event.UiEventModifierParams;
import io.vlinx.webview.dom.event.WheelEvent;
import io.vlinx.webview.dom.event.WheelEventParams;
import io.vlinx.webview.frame.Frame;
import io.vlinx.webview.ui.KeyModifiers;
import io.vlinx.webview.ui.Point;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** DOM mouse/wheel/key event values, their parameter builders, and the same events from real input. */
public final class DomInputEventsAcceptance {
    private static int checks;
    private static Frame frame;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static boolean iae(Runnable action) {
        try { action.run(); return false; }
        catch (IllegalArgumentException expected) { return true; }
    }

    private static Object js(String code) throws Exception {
        return frame.executeJavaScriptAsync(code).get(15, TimeUnit.SECONDS);
    }

    private static int num(String code) throws Exception {
        return ((Number) js(code)).intValue();
    }

    private static void values() {
        MouseEvent.Button[] buttons = MouseEvent.Button.values();
        for (int i = 0; i < 5; i++) {
            check("Button.of(" + i + ") round trips", MouseEvent.Button.of(i) == buttons[i] && buttons[i].number() == i);
        }
        check("Button.of(5) IAE", iae(() -> MouseEvent.Button.of(5)));
        check("Button.of(-1) IAE", iae(() -> MouseEvent.Button.of(-1)));
        WheelEvent.DeltaMode[] modes = WheelEvent.DeltaMode.values();
        for (int i = 0; i < 3; i++) {
            check("DeltaMode.of(" + i + ") round trips", WheelEvent.DeltaMode.of(i) == modes[i] && modes[i].mode() == i);
        }
        check("DeltaMode.of(3) IAE", iae(() -> WheelEvent.DeltaMode.of(3)));
        check("DomKeyCode has the 238 JxBrowser constants", DomKeyCode.values().length == 238
                && DomKeyCode.values()[0] == DomKeyCode.NONE);
        check("DomKeyCode code strings", "KeyA".equals(DomKeyCode.US_A.code()) && "Delete".equals(DomKeyCode.DEL.code())
                && DomKeyCode.NONE.code() == null && DomKeyCode.ofCode("Digit1") == DomKeyCode.DIGIT1);

        KeyModifiers shift = KeyModifiers.newBuilder().shiftDown(true).build();
        UiEventModifierParams ui = UiEventModifierParams.newBuilder()
                .eventParams(EventParams.newBuilder().bubbles(true).cancelable(true).build())
                .keyModifiers(shift).build();
        MouseEventParams.Builder mb = MouseEventParams.newBuilder();
        check("mouse builder setters return the builder", mb.uiEventModifierParams(ui) == mb
                && mb.clientLocation(Point.of(10, 20)) == mb && mb.screenLocation(Point.of(110, 220)) == mb
                && mb.button(MouseEvent.Button.RIGHT) == mb && mb.clickCount(2) == mb);
        MouseEventParams mp = mb.build();
        check("mouse params keep values", mp.isBubbles() && mp.isCancelable() && !mp.isTrusted()
                && mp.clientLocation().equals(Point.of(10, 20)) && mp.screenLocation().equals(Point.of(110, 220))
                && mp.button() == MouseEvent.Button.RIGHT && mp.clickCount() == 2 && mp.keyModifiers().isShiftDown());
        check("independent mouse builders", MouseEventParams.newBuilder().build().button() == MouseEvent.Button.MAIN);
        // 9.5.0 (checked against the jar): unset coordinates are empty points, click count 0;
        // offset and page locations are not part of what can be built and read back empty
        MouseEventParams empty = MouseEventParams.newBuilder().build();
        check("mouse params defaults as in 9.5.0", empty.clientLocation().equals(Point.empty()) && empty.screenLocation().equals(Point.empty())
                && empty.clickCount() == 0 && empty.offsetLocation().equals(Point.empty()) && empty.pageLocation().equals(Point.empty()));
        check("offsetLocation / pageLocation read back empty even with client and screen set",
                mp.offsetLocation().equals(Point.empty()) && mp.pageLocation().equals(Point.empty()));
        WheelEventParams.Builder wb = WheelEventParams.newBuilder();
        check("wheel builder setters return the builder", wb.mouseEventParams(mp) == wb && wb.deltaX(1.5) == wb
                && wb.deltaY(-3.25) == wb && wb.deltaMode(WheelEvent.DeltaMode.LINE) == wb);
        WheelEventParams wp = wb.build();
        check("wheel params keep values", wp.deltaX() == 1.5 && wp.deltaY() == -3.25 && wp.deltaMode() == WheelEvent.DeltaMode.LINE
                && wp.clientLocation().equals(Point.of(10, 20)) && wp.screenLocation().equals(Point.of(110, 220))
                && wp.button() == MouseEvent.Button.RIGHT && wp.clickCount() == 2 && wp.keyModifiers().isShiftDown()
                && wp.isBubbles() && wp.isCancelable() && !wp.isTrusted());
        KeyEventParams.Builder kb = KeyEventParams.newBuilder();
        check("key builder setters return the builder", kb.uiEventModifierParams(ui) == kb
                && kb.domKeyCode(DomKeyCode.US_A) == kb && kb.character("A") == kb);
        KeyEventParams kp = kb.build();
        check("key params keep values", kp.domKeyCode() == DomKeyCode.US_A && "A".equals(kp.character())
                && kp.keyModifiers().isShiftDown() && kp.isBubbles() && kp.isCancelable() && !kp.isTrusted());
        check("independent key builders", KeyEventParams.newBuilder().build().domKeyCode() == DomKeyCode.NONE);
    }

    private static void realMouse(Browser browser, Document d) throws Exception {
        Element target = d.findElementById("target").orElseThrow();
        LinkedBlockingQueue<Event> downs = new LinkedBlockingQueue<>();
        target.addEventListener(EventType.MOUSE_DOWN, downs::add, false);
        js("window.scrollTo(0, 120); window.seen = null; document.getElementById('target').addEventListener('mousedown',"
                + " e => seen = [e.clientX, e.clientY, e.screenX, e.screenY, e.offsetX, e.offsetY, e.pageX, e.pageY, e.button, e.detail]); 1");
        int top = num("Math.round(document.getElementById('target').getBoundingClientRect().top)");
        int x = 40, y = top + 15;
        browser.sendMouseMove(x, y, 0).get(5, TimeUnit.SECONDS);
        browser.sendMousePress(x, y, MouseButton.RIGHT, 1, 0).get(5, TimeUnit.SECONDS);
        browser.sendMouseRelease(x, y, MouseButton.RIGHT, 1, 0).get(5, TimeUnit.SECONDS);
        MouseEvent e = (MouseEvent) downs.poll(10, TimeUnit.SECONDS);
        check("received a real mousedown", e != null);
        @SuppressWarnings("unchecked")
        List<Object> seen = (List<Object>) ((io.vlinx.webview.js.JsArray) js("seen")).toList();
        int[] page = seen.stream().mapToInt(v -> ((Number) v).intValue()).toArray();
        System.out.println("OBSERVED page mousedown values " + java.util.Arrays.toString(page));
        check("clientLocation matches the page", e.clientLocation().equals(Point.of(page[0], page[1])));
        check("screenLocation matches the page", e.screenLocation().equals(Point.of(page[2], page[3])));
        check("offsetLocation is relative to the target", e.offsetLocation().equals(Point.of(page[4], page[5]))
                && page[4] == 40 - num("Math.round(document.getElementById('target').getBoundingClientRect().left)"));
        check("pageLocation includes the scroll offset", e.pageLocation().equals(Point.of(page[6], page[7]))
                && page[7] == page[1] + 120);
        check("button is RIGHT", e.button() == MouseEvent.Button.RIGHT && page[8] == 2);
        check("clickCount is 1", e.clickCount() == 1 && page[9] == 1);
        browser.sendMousePress(x, y, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
        browser.sendMouseRelease(x, y, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
        browser.sendMousePress(x, y, MouseButton.LEFT, 2, 0).get(5, TimeUnit.SECONDS);
        browser.sendMouseRelease(x, y, MouseButton.LEFT, 2, 0).get(5, TimeUnit.SECONDS);
        downs.poll(10, TimeUnit.SECONDS);
        MouseEvent second = (MouseEvent) downs.poll(10, TimeUnit.SECONDS);
        check("second press of a double click has clickCount 2", second != null && second.clickCount() == 2
                && second.button() == MouseEvent.Button.MAIN);

        LinkedBlockingQueue<Event> wheels = new LinkedBlockingQueue<>();
        target.addEventListener(EventType.WHEEL, wheels::add, false);
        js("window.wheelSeen = null; document.getElementById('target').addEventListener('wheel',"
                + " e => wheelSeen = [e.deltaX, e.deltaY, e.deltaMode]); 1");
        browser.sendMouseWheel(x, y, 0, -120, 0).get(5, TimeUnit.SECONDS);
        WheelEvent w = (WheelEvent) wheels.poll(10, TimeUnit.SECONDS);
        System.out.println("OBSERVED page wheelSeen=" + js("JSON.stringify(wheelSeen)") + " scrollY=" + js("scrollY"));
        check("received a real wheel event", w != null);
        @SuppressWarnings("unchecked")
        List<Object> ws = (List<Object>) ((io.vlinx.webview.js.JsArray) js("wheelSeen")).toList();
        System.out.println("OBSERVED page wheel values " + ws);
        check("deltaX matches the page", w.deltaX() == ((Number) ws.get(0)).doubleValue());
        check("deltaY matches the page and is non-zero", w.deltaY() == ((Number) ws.get(1)).doubleValue() && w.deltaY() != 0);
        check("deltaMode matches the page", w.deltaMode().mode() == ((Number) ws.get(2)).intValue());
    }

    private static void realKeys(Browser browser, Document d) throws Exception {
        Element field = d.findElementById("field").orElseThrow();
        LinkedBlockingQueue<Event> keys = new LinkedBlockingQueue<>();
        field.addEventListener(EventType.KEY_DOWN, keys::add, false);
        field.focus();
        int nativeA = NativeKeyCodes.fromSwing(java.awt.event.KeyEvent.VK_A);
        browser.sendKey(KeyEventKind.RAW_KEY_DOWN, 0x41, nativeA, 0, 'a', 'a').get(5, TimeUnit.SECONDS);
        browser.sendKey(KeyEventKind.CHAR, 0x41, nativeA, 0, 'a', 'a').get(5, TimeUnit.SECONDS);
        browser.sendKey(KeyEventKind.KEY_UP, 0x41, nativeA, 0, 'a', 'a').get(5, TimeUnit.SECONDS);
        KeyEvent k = (KeyEvent) keys.poll(10, TimeUnit.SECONDS);
        check("received a real keydown", k != null);
        check("KeyEvent.character is the printed character", "a".equals(k.character()));
        check("KeyEvent.domKeyCode is the physical key", k.domKeyCode() == DomKeyCode.US_A);
        int nativeEnter = NativeKeyCodes.fromSwing(java.awt.event.KeyEvent.VK_ENTER);
        browser.sendKey(KeyEventKind.RAW_KEY_DOWN, 0x0D, nativeEnter, 0, '\r', '\r').get(5, TimeUnit.SECONDS);
        browser.sendKey(KeyEventKind.KEY_UP, 0x0D, nativeEnter, 0, '\r', '\r').get(5, TimeUnit.SECONDS);
        KeyEvent enter = (KeyEvent) keys.poll(10, TimeUnit.SECONDS);
        check("non-printing key reports its key name", enter != null && "Enter".equals(enter.character())
                && enter.domKeyCode() == DomKeyCode.ENTER);
    }

    public static void main(String[] args) throws Exception {
        values();
        Path page = Files.createDirectories(Path.of(System.getProperty("user.home"), "Temp", "vlx-webview-dom-input"))
                .resolve("page.html");
        Files.writeString(page, """
                <!doctype html><meta charset="utf-8"><title>input</title>
                <body style="margin:0"><div style="height:200px"></div>
                <div id="target" style="margin-left:25px;width:200px;height:60px;background:#ddd">target</div>
                <input id="field"><div style="height:3000px"></div></body>
                """);
        CompletableFuture<Void> loaded = new CompletableFuture<>();
        Browser browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url(page.toUri().toString()).size(600, 400)
                .listener(event -> { if (event instanceof BrowserEvent.LoadFinished) loaded.complete(null); })
                .build());
        try {
            loaded.get(30, TimeUnit.SECONDS);
            browser.setFocus(true).get(5, TimeUnit.SECONDS);
            frame = browser.mainFrame().orElseThrow();
            Document d = frame.document().orElseThrow();
            realMouse(browser, d);
            realKeys(browser, d);
        } finally {
            browser.close();
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
