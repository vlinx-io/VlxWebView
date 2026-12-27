package io.vlinx.webview.integration;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.EventModifiers;
import io.vlinx.webview.KeyEventKind;
import io.vlinx.webview.browser.callback.input.CancelTouchCallback;
import io.vlinx.webview.browser.callback.input.EndTouchCallback;
import io.vlinx.webview.browser.callback.input.EnterMouseCallback;
import io.vlinx.webview.browser.callback.input.ExitMouseCallback;
import io.vlinx.webview.browser.callback.input.MoveMouseCallback;
import io.vlinx.webview.browser.callback.input.MoveMouseWheelCallback;
import io.vlinx.webview.browser.callback.input.MoveTouchCallback;
import io.vlinx.webview.browser.callback.input.PressKeyCallback;
import io.vlinx.webview.browser.callback.input.PressMouseCallback;
import io.vlinx.webview.browser.callback.input.ReleaseKeyCallback;
import io.vlinx.webview.browser.callback.input.ReleaseMouseCallback;
import io.vlinx.webview.browser.callback.input.StartTouchCallback;
import io.vlinx.webview.browser.callback.input.TypeKeyCallback;
import io.vlinx.webview.ui.KeyCode;
import io.vlinx.webview.ui.MouseButton;
import io.vlinx.webview.ui.Point;
import io.vlinx.webview.ui.TouchPoint;
import io.vlinx.webview.ui.event.KeyPressed;
import io.vlinx.webview.ui.event.KeyReleased;
import io.vlinx.webview.ui.event.KeyTyped;
import io.vlinx.webview.ui.event.MouseEntered;
import io.vlinx.webview.ui.event.MouseExited;
import io.vlinx.webview.ui.event.MouseMoved;
import io.vlinx.webview.ui.event.MousePressed;
import io.vlinx.webview.ui.event.MouseReleased;
import io.vlinx.webview.ui.event.MouseWheel;
import io.vlinx.webview.ui.event.TouchCanceled;
import io.vlinx.webview.ui.event.TouchEnded;
import io.vlinx.webview.ui.event.TouchMoved;
import io.vlinx.webview.ui.event.TouchStarted;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** The 13 synchronous input callbacks: suppress keeps the event from the page, proceed lets it through. */
public final class InputCallbacksAcceptance {
    private static int checks;
    private static Browser browser;

    private interface Action { void run() throws Exception; }

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static Object js(String code) throws Exception {
        return browser.executeJavaScript(code).get(20, TimeUnit.SECONDS);
    }

    private static boolean pageSaw(String type) throws Exception {
        for (int i = 0; i < 30; i++) {
            if (Boolean.TRUE.equals(js("log.includes('" + type + "')"))) return true;
            Thread.sleep(50);
        }
        return false;
    }

    private static boolean pageNeverSaw(String type) throws Exception {
        Thread.sleep(500);
        return !Boolean.TRUE.equals(js("log.includes('" + type + "')"));
    }

    /** suppress -> page does not see the DOM event; proceed -> it does. */
    private static void gate(String callback, String domType, Runnable suppress, Runnable proceed, Action act) throws Exception {
        suppress.run();
        js("log.length = 0; 1");
        act.run();
        check(callback + ".Response.suppress keeps " + domType + " from the page", pageNeverSaw(domType));
        proceed.run();
        js("log.length = 0; 1");
        act.run();
        check(callback + ".Response.proceed lets " + domType + " through", pageSaw(domType));
    }

    public static void main(String[] args) throws Exception {
        Path page = Files.createDirectories(Path.of(System.getProperty("user.home"), "Temp", "vlx-webview-input-callbacks"))
                .resolve("page.html");
        Files.writeString(page, "<!doctype html><meta charset=utf-8><body style=\"margin:0;height:2000px\">"
                + "<input id=t autofocus style=\"width:300px\"><script>window.log=[];"
                + "for (const t of ['mousemove','mousedown','mouseup','wheel','mouseover','mouseout','keydown','keypress','keyup',"
                + "'touchstart','touchmove','touchend','touchcancel']) addEventListener(t, e => log.push(e.type), {capture:true, passive:true});"
                + "</script></body>");
        CompletableFuture<Void> loaded = new CompletableFuture<>();
        browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url(page.toUri().toString()).size(400, 300)
                .listener(event -> { if (event instanceof BrowserEvent.LoadFinished) loaded.complete(null); })
                .build());
        try {
            loaded.get(30, TimeUnit.SECONDS);
            browser.setFocus(true).get(5, TimeUnit.SECONDS);
            js("document.getElementById('t').focus(); 1");
            // Warm-up input so the first real event is not lost after load.
            browser.sendMouseMove(5, 5, 0).get(5, TimeUnit.SECONDS);
            Thread.sleep(300);

            AtomicReference<Object> got = new AtomicReference<>();
            Point at = Point.of(120, 80);

            // Mouse via dispatch: the callback receives the dispatched event object.
            MouseMoved moved = MouseMoved.newBuilder(at).build();
            gate("MoveMouseCallback", "mousemove",
                    () -> browser.set(MoveMouseCallback.class, p -> { got.set(p.event()); return MoveMouseCallback.Response.suppress(); }),
                    () -> browser.set(MoveMouseCallback.class, p -> MoveMouseCallback.Response.proceed()),
                    () -> browser.dispatch(moved).get(5, TimeUnit.SECONDS));
            check("MoveMouseCallback.Params.event is the dispatched event", got.get() == moved);

            MousePressed pressed = MousePressed.newBuilder(at).button(MouseButton.PRIMARY).clickCount(1).build();
            MouseReleased released = MouseReleased.newBuilder(at).button(MouseButton.PRIMARY).clickCount(1).build();
            gate("PressMouseCallback", "mousedown",
                    () -> browser.set(PressMouseCallback.class, p -> { got.set(p.event()); return PressMouseCallback.Response.suppress(); }),
                    () -> browser.set(PressMouseCallback.class, p -> PressMouseCallback.Response.proceed()),
                    () -> { browser.dispatch(pressed).get(5, TimeUnit.SECONDS); browser.dispatch(released).get(5, TimeUnit.SECONDS); });
            check("PressMouseCallback.Params.event is the dispatched event", got.get() == pressed);
            gate("ReleaseMouseCallback", "mouseup",
                    () -> browser.set(ReleaseMouseCallback.class, p -> { got.set(p.event()); return ReleaseMouseCallback.Response.suppress(); }),
                    () -> browser.set(ReleaseMouseCallback.class, p -> ReleaseMouseCallback.Response.proceed()),
                    () -> { browser.dispatch(pressed).get(5, TimeUnit.SECONDS); browser.dispatch(released).get(5, TimeUnit.SECONDS); });
            check("ReleaseMouseCallback.Params.event is the dispatched event", got.get() == released);

            MouseWheel wheel = MouseWheel.newBuilder(at).deltaY(-120).build();
            gate("MoveMouseWheelCallback", "wheel",
                    () -> browser.set(MoveMouseWheelCallback.class, p -> { got.set(p.event()); return MoveMouseWheelCallback.Response.suppress(); }),
                    () -> browser.set(MoveMouseWheelCallback.class, p -> MoveMouseWheelCallback.Response.proceed()),
                    () -> browser.dispatch(wheel).get(5, TimeUnit.SECONDS));
            check("MoveMouseWheelCallback.Params.event is the dispatched event", got.get() == wheel);

            MouseExited exited = MouseExited.newBuilder(Point.of(0, 150)).build();
            MouseEntered entered = MouseEntered.newBuilder(at).build();
            gate("ExitMouseCallback", "mouseout",
                    () -> browser.set(ExitMouseCallback.class, p -> { got.set(p.event()); return ExitMouseCallback.Response.suppress(); }),
                    () -> browser.set(ExitMouseCallback.class, p -> ExitMouseCallback.Response.proceed()),
                    () -> { browser.dispatch(entered).get(5, TimeUnit.SECONDS); Thread.sleep(100); browser.dispatch(exited).get(5, TimeUnit.SECONDS); });
            check("ExitMouseCallback.Params.event is the dispatched event", got.get() == exited);
            gate("EnterMouseCallback", "mouseover",
                    () -> browser.set(EnterMouseCallback.class, p -> { got.set(p.event()); return EnterMouseCallback.Response.suppress(); }),
                    () -> browser.set(EnterMouseCallback.class, p -> EnterMouseCallback.Response.proceed()),
                    () -> { browser.dispatch(exited).get(5, TimeUnit.SECONDS); Thread.sleep(100); browser.dispatch(entered).get(5, TimeUnit.SECONDS); });
            check("EnterMouseCallback.Params.event is the dispatched event", got.get() == entered);

            // Keys via dispatch.
            KeyPressed keyDown = KeyPressed.newBuilder(KeyCode.KEY_CODE_A).keyChar('a').build();
            KeyTyped keyTyped = KeyTyped.newBuilder(KeyCode.KEY_CODE_A).keyChar('a').build();
            KeyReleased keyUp = KeyReleased.newBuilder(KeyCode.KEY_CODE_A).build();
            Action typeA = () -> {
                browser.dispatch(keyDown).get(5, TimeUnit.SECONDS);
                browser.dispatch(keyTyped).get(5, TimeUnit.SECONDS);
                browser.dispatch(keyUp).get(5, TimeUnit.SECONDS);
            };
            gate("PressKeyCallback", "keydown",
                    () -> browser.set(PressKeyCallback.class, p -> { got.set(p.event()); return PressKeyCallback.Response.suppress(); }),
                    () -> browser.set(PressKeyCallback.class, p -> PressKeyCallback.Response.proceed()), typeA);
            check("PressKeyCallback.Params.event is the dispatched event", got.get() == keyDown);
            gate("TypeKeyCallback", "keypress",
                    () -> browser.set(TypeKeyCallback.class, p -> { got.set(p.event()); return TypeKeyCallback.Response.suppress(); }),
                    () -> browser.set(TypeKeyCallback.class, p -> TypeKeyCallback.Response.proceed()), typeA);
            check("TypeKeyCallback.Params.event is the dispatched event", got.get() == keyTyped);
            gate("ReleaseKeyCallback", "keyup",
                    () -> browser.set(ReleaseKeyCallback.class, p -> { got.set(p.event()); return ReleaseKeyCallback.Response.suppress(); }),
                    () -> browser.set(ReleaseKeyCallback.class, p -> ReleaseKeyCallback.Response.proceed()), typeA);
            check("ReleaseKeyCallback.Params.event is the dispatched event", got.get() == keyUp);

            // Touch via dispatch.
            Point center = Point.of(150, 150);
            TouchStarted touchDown = TouchStarted.newBuilder(List.of(TouchPoint.newBuilder(1, center, TouchPoint.State.PRESSED).positionInWidget(center).build())).build();
            TouchPoint movedPoint = TouchPoint.newBuilder(1, Point.of(190, 180), TouchPoint.State.MOVED).positionInWidget(Point.of(190, 180)).build();
            TouchMoved touchMove = TouchMoved.newBuilder(List.of(movedPoint)).build();
            TouchEnded touchUp = TouchEnded.newBuilder(List.of())
                    .changedTouches(List.of(TouchPoint.newBuilder(1, Point.of(190, 180), TouchPoint.State.RELEASED).positionInWidget(Point.of(190, 180)).build())).build();
            TouchCanceled touchCancel = TouchCanceled.newBuilder(List.of())
                    .changedTouches(List.of(TouchPoint.newBuilder(1, center, TouchPoint.State.CANCELLED).positionInWidget(center).build())).build();
            Action fullTouch = () -> {
                browser.dispatch(touchDown).get(5, TimeUnit.SECONDS);
                browser.dispatch(touchMove).get(5, TimeUnit.SECONDS);
                browser.dispatch(touchUp).get(5, TimeUnit.SECONDS);
            };
            gate("StartTouchCallback", "touchstart",
                    () -> browser.set(StartTouchCallback.class, p -> { got.set(p.event()); return StartTouchCallback.Response.suppress(); }),
                    () -> browser.set(StartTouchCallback.class, p -> StartTouchCallback.Response.proceed()), fullTouch);
            check("StartTouchCallback.Params.event is the dispatched event", got.get() == touchDown);
            gate("MoveTouchCallback", "touchmove",
                    () -> browser.set(MoveTouchCallback.class, p -> { got.set(p.event()); return MoveTouchCallback.Response.suppress(); }),
                    () -> browser.set(MoveTouchCallback.class, p -> MoveTouchCallback.Response.proceed()), fullTouch);
            check("MoveTouchCallback.Params.event is the dispatched event", got.get() == touchMove);
            gate("EndTouchCallback", "touchend",
                    () -> browser.set(EndTouchCallback.class, p -> { got.set(p.event()); return EndTouchCallback.Response.suppress(); }),
                    () -> browser.set(EndTouchCallback.class, p -> EndTouchCallback.Response.proceed()), fullTouch);
            check("EndTouchCallback.Params.event is the dispatched event", got.get() == touchUp);
            Action cancelTouch = () -> {
                browser.dispatch(touchDown).get(5, TimeUnit.SECONDS);
                browser.dispatch(touchCancel).get(5, TimeUnit.SECONDS);
            };
            gate("CancelTouchCallback", "touchcancel",
                    () -> browser.set(CancelTouchCallback.class, p -> { got.set(p.event()); return CancelTouchCallback.Response.suppress(); }),
                    () -> browser.set(CancelTouchCallback.class, p -> CancelTouchCallback.Response.proceed()), cancelTouch);
            check("CancelTouchCallback.Params.event is the dispatched event", got.get() == touchCancel);

            // View path (send*): the callback gets an event built from the raw input.
            browser.set(PressMouseCallback.class, p -> { got.set(p.event()); return PressMouseCallback.Response.suppress(); });
            js("log.length = 0; 1");
            browser.sendMousePress(70, 90, io.vlinx.webview.MouseButton.RIGHT, 1, EventModifiers.SHIFT).get(5, TimeUnit.SECONDS);
            MousePressed viewPress = (MousePressed) got.get();
            check("view input passes the callback too (sendMousePress suppressed)", pageNeverSaw("mousedown"));
            check("built MousePressed carries location, button, click count and modifiers", viewPress.location().equals(Point.of(70, 90))
                    && viewPress.button() == MouseButton.SECONDARY && viewPress.clickCount() == 1 && viewPress.keyModifiers().isShiftDown());
            browser.set(PressMouseCallback.class, p -> PressMouseCallback.Response.proceed());
            browser.sendMouseRelease(70, 90, io.vlinx.webview.MouseButton.RIGHT, 1, 0).get(5, TimeUnit.SECONDS);

            browser.set(PressKeyCallback.class, p -> { got.set(p.event()); return PressKeyCallback.Response.suppress(); });
            js("log.length = 0; 1");
            browser.sendKey(KeyEventKind.RAW_KEY_DOWN, 0x42, 11, EventModifiers.CONTROL, 'b', 'b').get(5, TimeUnit.SECONDS);
            KeyPressed viewKey = (KeyPressed) got.get();
            check("view key input passes the callback too (sendKey suppressed)", pageNeverSaw("keydown"));
            check("built KeyPressed carries key code, character and modifiers", viewKey.keyCode() == KeyCode.KEY_CODE_B
                    && viewKey.keyChar() == 'b' && viewKey.keyModifiers().isControlDown());
            browser.sendKey(KeyEventKind.KEY_UP, 0x42, 11, EventModifiers.CONTROL, 'b', 'b').get(5, TimeUnit.SECONDS);

            // Throwing -> proceed; remove -> proceed.
            browser.set(PressKeyCallback.class, p -> { throw new IllegalStateException("boom"); });
            js("log.length = 0; 1");
            typeA.run();
            check("callback throwing -> proceed", pageSaw("keydown"));
            check("remove returns the removed callback", browser.remove(PressKeyCallback.class) != null
                    && browser.get(PressKeyCallback.class).isEmpty());
            js("log.length = 0; 1");
            typeA.run();
            check("without the callback the event goes through", pageSaw("keydown"));
        } finally {
            browser.close();
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
