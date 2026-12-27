package io.vlinx.webview.integration;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.frame.Frame;
import io.vlinx.webview.ui.KeyCode;
import io.vlinx.webview.ui.KeyLocation;
import io.vlinx.webview.ui.KeyModifiers;
import io.vlinx.webview.ui.MouseButton;
import io.vlinx.webview.ui.MouseModifiers;
import io.vlinx.webview.ui.Point;
import io.vlinx.webview.ui.ScrollType;
import io.vlinx.webview.ui.event.KeyPressed;
import io.vlinx.webview.ui.event.KeyReleased;
import io.vlinx.webview.ui.event.KeyTyped;
import io.vlinx.webview.ui.event.MouseDragged;
import io.vlinx.webview.ui.event.MouseEntered;
import io.vlinx.webview.ui.event.MouseExited;
import io.vlinx.webview.ui.event.MouseMoved;
import io.vlinx.webview.ui.event.MousePressed;
import io.vlinx.webview.ui.event.MouseReleased;
import io.vlinx.webview.ui.event.MouseWheel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** JxBrowser-shaped ui.event key/mouse events: value contracts and dispatch into a real page. */
public final class UiInputEventsAcceptance {
    private static int checks;
    private static Frame frame;
    private static Browser browser;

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

    /** Waits until the page logged an event matching the predicate (JS expression over e). */
    private static boolean seen(String predicate) throws Exception {
        for (int i = 0; i < 40; i++) {
            if (Boolean.TRUE.equals(js("log.some(e => " + predicate + ")"))) return true;
            Thread.sleep(50);
        }
        System.out.println("OBSERVED log " + js("JSON.stringify(log)"));
        return false;
    }

    private static void clear() throws Exception {
        js("log.length = 0; 1");
    }

    private static void values() {
        check("KeyCode has the 178 JxBrowser constants", KeyCode.values().length == 178 && KeyCode.values()[0] == KeyCode.UNKNOWN);
        check("KeyCode numbers are Windows virtual keys", KeyCode.KEY_CODE_A.number() == 0x41 && KeyCode.KEY_CODE_RETURN.number() == 0x0D
                && KeyCode.KEY_CODE_F1.number() == 0x70 && KeyCode.KEY_CODE_NUMPAD1.number() == 0x61);
        check("KeyCode.forNumber round trips", KeyCode.forNumber(0x41) == KeyCode.KEY_CODE_A && KeyCode.forNumber(0x0D) == KeyCode.KEY_CODE_RETURN);
        check("KeyCode.forNumber of an alias gives the first declared", KeyCode.forNumber(0x15) == KeyCode.KEY_CODE_KANA);
        check("KeyCode.forNumber unknown -> UNKNOWN", KeyCode.forNumber(0x3FF) == KeyCode.UNKNOWN);
        check("MouseButton constants in JxBrowser order", Arrays.toString(MouseButton.values())
                .equals("[NO_BUTTON, PRIMARY, MIDDLE, SECONDARY, BACK, FORWARD, ERASER]"));
        check("ScrollType constants", Arrays.toString(ScrollType.values()).equals("[UNIT_SCROLL, BLOCK_SCROLL]"));

        KeyModifiers shift = KeyModifiers.newBuilder().shiftDown(true).build();
        MouseModifiers left = MouseModifiers.newBuilder().primaryButtonDown(true).build();
        Point at = Point.of(10, 20), screen = Point.of(110, 220);

        KeyPressed.Builder kp = KeyPressed.newBuilder(KeyCode.KEY_CODE_A);
        check("KeyPressed builder setters return it", kp.keyModifiers(shift) == kp && kp.keyLocation(KeyLocation.LEFT) == kp && kp.keyChar('a') == kp);
        KeyPressed pressed = kp.build();
        check("KeyPressed getters", pressed.keyCode() == KeyCode.KEY_CODE_A && pressed.keyModifiers().isShiftDown()
                && pressed.keyLocation() == KeyLocation.LEFT && pressed.keyChar() == 'a');
        KeyPressed plain = KeyPressed.newBuilder(KeyCode.KEY_CODE_SHIFT).build();
        check("KeyPressed defaults", !plain.keyModifiers().isShiftDown() && plain.keyLocation() == KeyLocation.STANDARD && plain.keyChar() == 0);
        KeyTyped.Builder kt = KeyTyped.newBuilder(KeyCode.KEY_CODE_B);
        check("KeyTyped builder setters return it", kt.keyModifiers(shift) == kt && kt.keyLocation(KeyLocation.RIGHT) == kt && kt.keyChar('B') == kt);
        KeyTyped typed = kt.build();
        check("KeyTyped getters", typed.keyCode() == KeyCode.KEY_CODE_B && typed.keyModifiers().isShiftDown()
                && typed.keyLocation() == KeyLocation.RIGHT && typed.keyChar() == 'B');
        KeyReleased.Builder kr = KeyReleased.newBuilder(KeyCode.KEY_CODE_NUMPAD1);
        check("KeyReleased builder setters return it", kr.keyModifiers(shift) == kr && kr.keyLocation(KeyLocation.NUMERIC_KEYPAD) == kr);
        KeyReleased released = kr.build();
        check("KeyReleased getters", released.keyCode() == KeyCode.KEY_CODE_NUMPAD1 && released.keyModifiers().isShiftDown()
                && released.keyLocation() == KeyLocation.NUMERIC_KEYPAD);

        MousePressed.Builder mp = MousePressed.newBuilder(at);
        check("MousePressed builder setters return it", mp.locationOnScreen(screen) == mp && mp.button(MouseButton.SECONDARY) == mp
                && mp.keyModifiers(shift) == mp && mp.mouseModifiers(left) == mp && mp.clickCount(2) == mp);
        MousePressed mpe = mp.build();
        check("MousePressed getters", mpe.location().equals(at) && mpe.locationOnScreen().equals(screen) && mpe.button() == MouseButton.SECONDARY
                && mpe.keyModifiers().isShiftDown() && mpe.mouseModifiers().isPrimaryButtonDown() && mpe.clickCount() == 2);
        MousePressed mpd = MousePressed.newBuilder(at).build();
        check("MousePressed defaults", mpd.locationOnScreen().equals(at) && mpd.button() == MouseButton.PRIMARY && mpd.clickCount() == 1
                && !mpd.mouseModifiers().isPrimaryButtonDown());
        check("MousePressed negative clickCount IAE", iae(() -> MousePressed.newBuilder(at).clickCount(-1)));
        MouseReleased.Builder mr = MouseReleased.newBuilder(at);
        check("MouseReleased builder setters return it", mr.locationOnScreen(screen) == mr && mr.button(MouseButton.MIDDLE) == mr
                && mr.keyModifiers(shift) == mr && mr.mouseModifiers(left) == mr && mr.clickCount(3) == mr);
        MouseReleased mre = mr.build();
        check("MouseReleased getters", mre.location().equals(at) && mre.locationOnScreen().equals(screen) && mre.button() == MouseButton.MIDDLE
                && mre.keyModifiers().isShiftDown() && mre.mouseModifiers().isPrimaryButtonDown() && mre.clickCount() == 3);
        check("MouseReleased negative clickCount IAE", iae(() -> MouseReleased.newBuilder(at).clickCount(-2)));
        MouseMoved.Builder mm = MouseMoved.newBuilder(at);
        check("MouseMoved builder setters return it", mm.locationOnScreen(screen) == mm && mm.keyModifiers(shift) == mm && mm.mouseModifiers(left) == mm);
        MouseMoved mme = mm.build();
        check("MouseMoved getters", mme.location().equals(at) && mme.locationOnScreen().equals(screen) && mme.keyModifiers().isShiftDown()
                && mme.mouseModifiers().isPrimaryButtonDown());
        MouseDragged.Builder md = MouseDragged.newBuilder(at);
        check("MouseDragged builder setters return it", md.locationOnScreen(screen) == md && md.button(MouseButton.SECONDARY) == md
                && md.keyModifiers(shift) == md && md.mouseModifiers(left) == md);
        MouseDragged mde = md.build();
        check("MouseDragged getters", mde.location().equals(at) && mde.locationOnScreen().equals(screen) && mde.button() == MouseButton.SECONDARY
                && mde.keyModifiers().isShiftDown() && mde.mouseModifiers().isPrimaryButtonDown());
        MouseWheel.Builder mw = MouseWheel.newBuilder(at);
        check("MouseWheel builder setters return it", mw.locationOnScreen(screen) == mw && mw.keyModifiers(shift) == mw
                && mw.scrollType(ScrollType.BLOCK_SCROLL) == mw && mw.deltaX(1.5f) == mw && mw.deltaY(-2.25f) == mw);
        MouseWheel mwe = mw.build();
        check("MouseWheel getters", mwe.location().equals(at) && mwe.locationOnScreen().equals(screen) && mwe.keyModifiers().isShiftDown()
                && mwe.scrollType() == ScrollType.BLOCK_SCROLL && mwe.deltaX() == 1.5f && mwe.deltaY() == -2.25f);
        check("MouseWheel defaults", MouseWheel.newBuilder(at).build().scrollType() == ScrollType.UNIT_SCROLL);
        MouseEntered.Builder me = MouseEntered.newBuilder(at);
        check("MouseEntered builder setters return it", me.locationOnScreen(screen) == me && me.button(MouseButton.PRIMARY) == me
                && me.keyModifiers(shift) == me && me.mouseModifiers(left) == me);
        check("MouseEntered getters", me.build().location().equals(at) && me.build().locationOnScreen().equals(screen));
        MouseExited.Builder mx = MouseExited.newBuilder(at);
        check("MouseExited builder setters return it", mx.locationOnScreen(screen) == mx && mx.button(MouseButton.PRIMARY) == mx
                && mx.keyModifiers(shift) == mx && mx.mouseModifiers(left) == mx);
        check("MouseExited getters", mx.build().location().equals(at) && mx.build().locationOnScreen().equals(screen));
    }

    private static void mouse() throws Exception {
        MouseModifiers left = MouseModifiers.newBuilder().primaryButtonDown(true).build();
        MouseModifiers none = MouseModifiers.newBuilder().build();
        clear();
        browser.dispatch(MouseMoved.newBuilder(Point.of(50, 60)).build()).get(5, TimeUnit.SECONDS);
        check("MouseMoved -> mousemove at location, no buttons", seen("e.t==='mousemove'&&e.x===50&&e.y===60&&e.buttons===0&&e.trusted"));
        clear();
        browser.dispatch(MousePressed.newBuilder(Point.of(50, 60)).button(MouseButton.PRIMARY).mouseModifiers(left).build()).get(5, TimeUnit.SECONDS);
        check("MousePressed PRIMARY -> mousedown button 0", seen("e.t==='mousedown'&&e.b===0&&e.buttons===1&&e.d===1&&e.trusted"));
        browser.dispatch(MouseDragged.newBuilder(Point.of(70, 80)).button(MouseButton.PRIMARY).build()).get(5, TimeUnit.SECONDS);
        check("MouseDragged -> mousemove with the button held", seen("e.t==='mousemove'&&e.x===70&&e.y===80&&e.buttons===1"));
        browser.dispatch(MouseReleased.newBuilder(Point.of(70, 80)).button(MouseButton.PRIMARY).mouseModifiers(none).build()).get(5, TimeUnit.SECONDS);
        check("MouseReleased PRIMARY -> mouseup button 0", seen("e.t==='mouseup'&&e.b===0&&e.buttons===0&&e.trusted"));
        clear();
        browser.dispatch(MousePressed.newBuilder(Point.of(50, 60)).button(MouseButton.PRIMARY).clickCount(2).build()).get(5, TimeUnit.SECONDS);
        check("clickCount reaches the page as detail", seen("e.t==='mousedown'&&e.d===2"));
        browser.dispatch(MouseReleased.newBuilder(Point.of(50, 60)).button(MouseButton.PRIMARY).clickCount(2).build()).get(5, TimeUnit.SECONDS);
        clear();
        browser.dispatch(MousePressed.newBuilder(Point.of(50, 60)).button(MouseButton.SECONDARY).build()).get(5, TimeUnit.SECONDS);
        check("MousePressed SECONDARY -> mousedown button 2", seen("e.t==='mousedown'&&e.b===2"));
        browser.dispatch(MouseReleased.newBuilder(Point.of(50, 60)).button(MouseButton.SECONDARY).build()).get(5, TimeUnit.SECONDS);
        check("MouseReleased SECONDARY -> mouseup button 2", seen("e.t==='mouseup'&&e.b===2"));
        clear();
        browser.dispatch(MousePressed.newBuilder(Point.of(50, 60)).button(MouseButton.MIDDLE).build()).get(5, TimeUnit.SECONDS);
        browser.dispatch(MouseReleased.newBuilder(Point.of(50, 60)).button(MouseButton.MIDDLE).build()).get(5, TimeUnit.SECONDS);
        check("MIDDLE -> button 1", seen("e.t==='mousedown'&&e.b===1") && seen("e.t==='mouseup'&&e.b===1"));
        clear();
        browser.dispatch(MousePressed.newBuilder(Point.of(50, 60)).button(MouseButton.BACK).build()).get(5, TimeUnit.SECONDS);
        browser.dispatch(MouseReleased.newBuilder(Point.of(50, 60)).button(MouseButton.BACK).build()).get(5, TimeUnit.SECONDS);
        // Windows: Chromium takes the back/forward button press for history navigation, the page only sees the release
        boolean windows = System.getProperty("os.name").startsWith("Windows");
        check("BACK -> button 3" + (windows ? " (mouseup; Windows keeps the press for navigation)" : ""),
                (windows || seen("e.t==='mousedown'&&e.b===3")) && seen("e.t==='mouseup'&&e.b===3"));
        clear();
        browser.dispatch(MousePressed.newBuilder(Point.of(50, 60)).button(MouseButton.FORWARD).build()).get(5, TimeUnit.SECONDS);
        browser.dispatch(MouseReleased.newBuilder(Point.of(50, 60)).button(MouseButton.FORWARD).build()).get(5, TimeUnit.SECONDS);
        check("FORWARD -> button 4" + (windows ? " (mouseup; Windows keeps the press for navigation)" : ""),
                (windows || seen("e.t==='mousedown'&&e.b===4")) && seen("e.t==='mouseup'&&e.b===4"));
        clear();
        browser.dispatch(MousePressed.newBuilder(Point.of(50, 60)).keyModifiers(KeyModifiers.newBuilder().shiftDown(true).build()).build()).get(5, TimeUnit.SECONDS);
        browser.dispatch(MouseReleased.newBuilder(Point.of(50, 60)).build()).get(5, TimeUnit.SECONDS);
        check("key modifiers reach mouse events", seen("e.t==='mousedown'&&e.shift"));
        clear();
        browser.dispatch(MouseWheel.newBuilder(Point.of(50, 60)).deltaY(-120f).build()).get(5, TimeUnit.SECONDS);
        // one notch: 120 px on macOS and Linux; Chromium on Windows turns it into 100 px (three lines)
        int notch = windows ? 100 : 120;
        check("MouseWheel UNIT_SCROLL -> wheel in pixels (" + notch + ")", seen("e.t==='wheel'&&e.dy===" + notch + "&&e.dm===0"));
        Thread.sleep(400);
        double before = ((Number) js("scrollY")).doubleValue();
        clear();
        browser.dispatch(MouseWheel.newBuilder(Point.of(50, 60)).scrollType(ScrollType.BLOCK_SCROLL).deltaY(-1f).build()).get(5, TimeUnit.SECONDS);
        // a page: the viewport height (300 px) on macOS and Linux; Chromium on Windows keeps an overlap between pages (250 px)
        int page = windows ? 250 : 300;
        check("MouseWheel BLOCK_SCROLL -> a wheel of one page (" + page + ")", seen("e.t==='wheel'&&e.dy===" + page));
        Thread.sleep(600);
        double after = ((Number) js("scrollY")).doubleValue();
        System.out.println("OBSERVED page scroll " + before + " -> " + after + " (innerHeight " + js("innerHeight") + ")");
        check("BLOCK_SCROLL scrolls about a page", after - before > 150);
        clear();
        browser.dispatch(MouseExited.newBuilder(Point.of(399, 299)).build()).get(5, TimeUnit.SECONDS);
        browser.dispatch(MouseEntered.newBuilder(Point.of(40, 40)).build()).get(5, TimeUnit.SECONDS);
        check("MouseExited / MouseEntered -> mouseout / mouseover", seen("e.t==='mouseout'") && seen("e.t==='mouseover'"));
    }

    private static void keys() throws Exception {
        js("var f = document.getElementById('field'); f.value = ''; f.focus(); 1");
        clear();
        browser.dispatch(KeyPressed.newBuilder(KeyCode.KEY_CODE_A).keyChar('a').build()).get(5, TimeUnit.SECONDS);
        browser.dispatch(KeyTyped.newBuilder(KeyCode.KEY_CODE_A).keyChar('a').build()).get(5, TimeUnit.SECONDS);
        browser.dispatch(KeyReleased.newBuilder(KeyCode.KEY_CODE_A).build()).get(5, TimeUnit.SECONDS);
        check("KeyPressed -> keydown key a code KeyA", seen("e.t==='keydown'&&e.key==='a'&&e.code==='KeyA'&&e.trusted"));
        check("KeyTyped -> keypress / text input", seen("e.t==='keypress'&&e.key==='a'") && "a".equals(js("f.value")));
        check("KeyReleased -> keyup", seen("e.t==='keyup'&&e.code==='KeyA'"));
        clear();
        browser.dispatch(KeyPressed.newBuilder(KeyCode.KEY_CODE_B).keyChar('B')
                .keyModifiers(KeyModifiers.newBuilder().shiftDown(true).build()).build()).get(5, TimeUnit.SECONDS);
        browser.dispatch(KeyTyped.newBuilder(KeyCode.KEY_CODE_B).keyChar('B')
                .keyModifiers(KeyModifiers.newBuilder().shiftDown(true).build()).build()).get(5, TimeUnit.SECONDS);
        browser.dispatch(KeyReleased.newBuilder(KeyCode.KEY_CODE_B).build()).get(5, TimeUnit.SECONDS);
        check("key modifiers reach key events", seen("e.t==='keydown'&&e.shift&&e.code==='KeyB'") && "aB".equals(js("f.value")));
        clear();
        browser.dispatch(KeyPressed.newBuilder(KeyCode.KEY_CODE_BACK).build()).get(5, TimeUnit.SECONDS);
        browser.dispatch(KeyReleased.newBuilder(KeyCode.KEY_CODE_BACK).build()).get(5, TimeUnit.SECONDS);
        check("Backspace edits the field", seen("e.t==='keydown'&&e.key==='Backspace'") && "a".equals(js("f.value")));
        clear();
        browser.dispatch(KeyPressed.newBuilder(KeyCode.KEY_CODE_RETURN).keyChar('\r').build()).get(5, TimeUnit.SECONDS);
        browser.dispatch(KeyReleased.newBuilder(KeyCode.KEY_CODE_RETURN).build()).get(5, TimeUnit.SECONDS);
        check("Return -> Enter", seen("e.t==='keydown'&&e.key==='Enter'&&e.code==='Enter'"));
        clear();
        browser.dispatch(KeyPressed.newBuilder(KeyCode.KEY_CODE_SHIFT).keyLocation(KeyLocation.LEFT)
                .keyModifiers(KeyModifiers.newBuilder().shiftDown(true).build()).build()).get(5, TimeUnit.SECONDS);
        browser.dispatch(KeyReleased.newBuilder(KeyCode.KEY_CODE_SHIFT).keyLocation(KeyLocation.LEFT).build()).get(5, TimeUnit.SECONDS);
        check("keyLocation LEFT -> location 1", seen("e.t==='keydown'&&e.key==='Shift'&&e.loc===1"));
        clear();
        browser.dispatch(KeyPressed.newBuilder(KeyCode.KEY_CODE_SHIFT).keyLocation(KeyLocation.RIGHT)
                .keyModifiers(KeyModifiers.newBuilder().shiftDown(true).build()).build()).get(5, TimeUnit.SECONDS);
        browser.dispatch(KeyReleased.newBuilder(KeyCode.KEY_CODE_SHIFT).keyLocation(KeyLocation.RIGHT).build()).get(5, TimeUnit.SECONDS);
        check("keyLocation RIGHT -> location 2", seen("e.t==='keydown'&&e.key==='Shift'&&e.loc===2"));
        clear();
        browser.dispatch(KeyPressed.newBuilder(KeyCode.KEY_CODE_NUMPAD1).keyChar('1').keyLocation(KeyLocation.NUMERIC_KEYPAD).build()).get(5, TimeUnit.SECONDS);
        browser.dispatch(KeyReleased.newBuilder(KeyCode.KEY_CODE_NUMPAD1).keyLocation(KeyLocation.NUMERIC_KEYPAD).build()).get(5, TimeUnit.SECONDS);
        check("keyLocation NUMERIC_KEYPAD -> location 3", seen("e.t==='keydown'&&e.loc===3"));
    }

    public static void main(String[] args) throws Exception {
        values();
        Path page = Files.createDirectories(Path.of(System.getProperty("user.home"), "Temp", "vlx-webview-ui-input"))
                .resolve("page.html");
        Files.writeString(page, """
                <!doctype html><meta charset="utf-8"><title>ui input</title>
                <body style="margin:0"><input id="field" style="position:absolute;left:200px;top:5px">
                <div style="height:6000px"></div>
                <script>
                  window.log = [];
                  for (const t of ['mousedown','mouseup','mousemove','mouseover','mouseout','wheel','keydown','keypress','keyup'])
                    document.addEventListener(t, e => log.push({t: e.type, x: e.clientX, y: e.clientY, b: e.button, buttons: e.buttons,
                      d: e.detail, key: e.key, code: e.code, loc: e.location, shift: e.shiftKey, dy: e.deltaY, dm: e.deltaMode,
                      trusted: e.isTrusted}), true);
                  document.addEventListener('contextmenu', e => e.preventDefault());
                </script></body>
                """);
        CompletableFuture<Void> loaded = new CompletableFuture<>();
        browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url(page.toUri().toString()).size(400, 300)
                .listener(event -> { if (event instanceof BrowserEvent.LoadFinished) loaded.complete(null); })
                .build());
        try {
            loaded.get(30, TimeUnit.SECONDS);
            browser.setFocus(true).get(5, TimeUnit.SECONDS);
            frame = browser.mainFrame().orElseThrow();
            mouse();
            keys();
        } finally {
            browser.close();
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
