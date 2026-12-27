package io.vlinx.webview.integration;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.MouseButton;
import io.vlinx.webview.dom.Document;
import io.vlinx.webview.dom.Element;
import io.vlinx.webview.dom.event.CustomEvent;
import io.vlinx.webview.dom.event.CustomEventParams;
import io.vlinx.webview.dom.event.Event;
import io.vlinx.webview.dom.event.EventParams;
import io.vlinx.webview.dom.event.EventPhase;
import io.vlinx.webview.dom.event.EventType;
import io.vlinx.webview.dom.event.KeyEvent;
import io.vlinx.webview.dom.event.UiEventModifier;
import io.vlinx.webview.dom.event.UiEventModifierParams;
import io.vlinx.webview.event.Observer;
import io.vlinx.webview.frame.Frame;
import io.vlinx.webview.ui.KeyModifiers;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** DOM events from Java: EventType, EventParams, EventTarget listeners, Event fields, CustomEvent and UI modifiers. */
public final class DomEventsAcceptance {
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
        // Pure values.
        check("EventType.of / value", EventType.of("my-event").value().equals("my-event"));
        check("EventType.of blank IAE", throwsType(IllegalArgumentException.class, () -> EventType.of(" ")));
        EventParams.Builder pb = EventParams.newBuilder();
        check("EventParams.Builder setters return it", pb.bubbles(true) == pb && pb.cancelable(true) == pb);
        EventParams params = pb.build();
        check("EventParams getters", params.isBubbles() && params.isCancelable() && !params.isTrusted());
        EventParams plain = EventParams.newBuilder().build();
        check("EventParams defaults", !plain.isBubbles() && !plain.isCancelable());
        KeyModifiers ctrl = KeyModifiers.newBuilder().controlDown(true).build();
        UiEventModifierParams.Builder ub = UiEventModifierParams.newBuilder();
        check("UiEventModifierParams.Builder setters return it", ub.eventParams(params) == ub && ub.keyModifiers(ctrl) == ub);
        UiEventModifierParams ui = ub.build();
        check("UiEventModifierParams getters", ui.isBubbles() && ui.isCancelable() && !ui.isTrusted() && ui.keyModifiers().isControlDown());

        Path page = Files.createDirectories(Path.of(System.getProperty("user.home"), "Temp", "vlx-webview-dom-events")).resolve("page.html");
        Files.writeString(page, "<!doctype html><body style=\"margin:0\"><div id=outer><button id=b style=\"width:200px;height:60px\">button</button></div>"
                + "<input id=i><script>window.seen=[];document.getElementById('b').addEventListener('ping', e => seen.push(e.type + '|' + JSON.stringify(e.detail)));"
                + "document.getElementById('b').addEventListener('cancelme', e => e.preventDefault());</script></body>");
        CompletableFuture<Void> loaded = new CompletableFuture<>();
        Browser browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url(page.toUri().toString()).size(400, 300)
                .listener(e -> { if (e instanceof BrowserEvent.LoadFinished) loaded.complete(null); })
                .build());
        try {
            loaded.get(30, TimeUnit.SECONDS);
            Frame frame = browser.mainFrame().orElseThrow();
            Document document = frame.document().orElseThrow();
            Element outer = document.findElementById("outer").orElseThrow();
            Element button = document.findElementById("b").orElseThrow();

            // Listeners: capture on outer, at-target on button, bubble on outer.
            BlockingQueue<Event> capture = new LinkedBlockingQueue<>(), target = new LinkedBlockingQueue<>(), bubble = new LinkedBlockingQueue<>();
            Observer<Event> onCapture = capture::add, onTarget = target::add, onBubble = bubble::add;
            outer.addEventListener(EventType.CLICK, onCapture, true);
            button.addEventListener(EventType.CLICK, onTarget, false);
            outer.addEventListener(EventType.CLICK, onBubble, false);
            check("EventTarget.eventListeners lists by phase", outer.eventListeners(EventType.CLICK, true).equals(List.of(onCapture))
                    && outer.eventListeners(EventType.CLICK, false).equals(List.of(onBubble))
                    && button.eventListeners(EventType.CLICK, false).equals(List.of(onTarget)));

            browser.setFocus(true).get(5, TimeUnit.SECONDS);
            browser.sendMouseMove(50, 30, 0).get(5, TimeUnit.SECONDS);
            browser.sendMousePress(50, 30, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
            browser.sendMouseRelease(50, 30, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
            Event c = capture.poll(10, TimeUnit.SECONDS), t = target.poll(10, TimeUnit.SECONDS), b = bubble.poll(10, TimeUnit.SECONDS);
            check("real click reaches capture, target and bubble listeners", c != null && t != null && b != null);
            check("Event.type", t.type().equals(EventType.CLICK));
            check("Event.target is the button for all three", c.target().orElse(null) == button && t.target().orElse(null) == button
                    && b.target().orElse(null) == button);
            check("Event.currentTarget is where the listener sits", c.currentTarget().orElse(null) == outer
                    && t.currentTarget().orElse(null) == button && b.currentTarget().orElse(null) == outer);
            check("Event.phase: CAPTURING / AT_TARGET / BUBBLING", c.phase() == EventPhase.CAPTURING_PHASE
                    && t.phase() == EventPhase.AT_TARGET && b.phase() == EventPhase.BUBBLING_PHASE);
            check("Event.isBubbles / isCancelable / isTrusted for a real click", t.isBubbles() && t.isCancelable() && t.isTrusted());

            // removeEventListener.
            outer.removeEventListener(EventType.CLICK, onBubble, false);
            check("removeEventListener drops it", outer.eventListeners(EventType.CLICK, false).isEmpty());

            // dispatch: synthetic, not trusted; return value reflects the page's preventDefault.
            BlockingQueue<Event> synthetic = new LinkedBlockingQueue<>();
            button.addEventListener(EventType.of("synthetic"), synthetic::add, false);
            boolean notPrevented = button.dispatch(document.createEvent(EventType.of("synthetic"), EventParams.newBuilder().bubbles(false).cancelable(true).build()));
            Event s = synthetic.poll(10, TimeUnit.SECONDS);
            check("EventTarget.dispatch delivers; not trusted; flags as built", notPrevented && s != null && !s.isTrusted()
                    && !s.isBubbles() && s.isCancelable());
            check("dispatch returns false when the page prevents default",
                    !button.dispatch(document.createEvent(EventType.of("cancelme"), EventParams.newBuilder().cancelable(true).build())));

            // CustomEvent.
            CustomEventParams.Builder cb = CustomEventParams.newBuilder(document);
            check("CustomEventParams.Builder setters return it", cb.detail(Map.of("n", 7)) == cb && cb.eventParams(params) == cb);
            CustomEventParams cp = cb.build();
            check("CustomEventParams getters", cp.isBubbles() && cp.isCancelable() && !cp.isTrusted() && cp.detail() != null);
            BlockingQueue<Event> pings = new LinkedBlockingQueue<>();
            button.addEventListener(EventType.of("ping"), pings::add, false);
            button.dispatch(document.createCustomEvent(EventType.of("ping"), cp));
            Event ping = pings.poll(10, TimeUnit.SECONDS);
            Object pageSeen = frame.executeJavaScript("seen.join(';')");
            System.out.println("OBSERVED custom " + ping + " page=" + pageSeen);
            check("page receives the custom detail", String.valueOf(pageSeen).equals("ping|{\"n\":7}"));
            Object detail = ping instanceof CustomEvent ce ? ce.detail() : null;
            System.out.println("OBSERVED detail " + detail + " (" + (detail == null ? null : detail.getClass().getSimpleName()) + ")");
            check("Java listener receives a CustomEvent with the detail (JSON copy)", detail instanceof Map<?, ?> map
                    && ((Number) map.get("n")).intValue() == 7);

            // UiEventModifier.keyModifiers from a real key press with Shift.
            BlockingQueue<Event> keys = new LinkedBlockingQueue<>();
            Element input = document.findElementById("i").orElseThrow();
            input.addEventListener(EventType.KEY_DOWN, keys::add, false);
            frame.executeJavaScript("document.getElementById('i').focus(); 1");
            browser.dispatch(io.vlinx.webview.ui.event.KeyPressed.newBuilder(io.vlinx.webview.ui.KeyCode.KEY_CODE_A)
                    .keyChar('A').keyModifiers(KeyModifiers.newBuilder().shiftDown(true).build()).build()).get(5, TimeUnit.SECONDS);
            Event key = keys.poll(10, TimeUnit.SECONDS);
            check("UiEventModifier.keyModifiers from a real key event", key instanceof UiEventModifier um && um.keyModifiers().isShiftDown()
                    && key instanceof KeyEvent);
        } finally {
            browser.close();
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
