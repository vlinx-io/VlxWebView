package io.vlinx.webview.integration;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.EventModifiers;
import io.vlinx.webview.MouseButton;
import io.vlinx.webview.protocol.BodyReader;
import io.vlinx.webview.protocol.BodyWriter;
import io.vlinx.webview.ui.KeyModifiers;
import io.vlinx.webview.ui.Point;
import io.vlinx.webview.ui.event.MouseEntered;
import io.vlinx.webview.ui.event.MouseExited;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Internal CEF synthetic regression for button bits and raw modifier bits; does not cover UI toolkits or OS input. */
public final class EventModifiersAcceptance {
    /** Converts EventModifiers button state bits into MouseModifiers. */
    private static io.vlinx.webview.ui.MouseModifiers mouse(int flags) {
        return io.vlinx.webview.ui.MouseModifiers.newBuilder()
                .primaryButtonDown((flags & io.vlinx.webview.EventModifiers.LEFT_BUTTON_DOWN) != 0)
                .middleButtonDown((flags & io.vlinx.webview.EventModifiers.MIDDLE_BUTTON_DOWN) != 0)
                .secondaryButtonDown((flags & io.vlinx.webview.EventModifiers.RIGHT_BUTTON_DOWN) != 0)
                .build();
    }

    private static int checks;
    private static int failures;
    private static final String PAGE = """
            <!doctype html><meta charset="utf-8"><title>Modifier state</title>
            <style>html,body{margin:0;width:100%;height:100%;user-select:none}body{background:#eef}</style>
            <div id="ready">ready</div><script>
            window.inputEvents=[];
            for(const type of ['mousedown','mouseup','mousemove','mouseover','mouseout']) {
              document.addEventListener(type,e=>{
                inputEvents.push({type:e.type,button:e.button,buttons:e.buttons,
                  x:e.clientX,y:e.clientY,shift:e.shiftKey,control:e.ctrlKey,
                  alt:e.altKey,meta:e.metaKey,trusted:e.isTrusted});
                if(type==='mousedown')e.preventDefault();
              },true);
            }
            document.addEventListener('contextmenu',e=>e.preventDefault());
            </script>
            """;

    private static void check(String name, boolean accepted) {
        checks++;
        if (accepted) System.out.println("PASS " + name);
        else { failures++; System.out.println("FAIL " + name); }
    }

    private static Object evaluate(Browser browser, String expression) throws Exception {
        return browser.executeJavaScript(expression).get(5, TimeUnit.SECONDS);
    }

    private static void clear(Browser browser) throws Exception {
        evaluate(browser, "inputEvents.length=0");
    }

    private static void expect(Browser browser, String name, String predicate) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        boolean observed = false;
        do {
            observed = Boolean.TRUE.equals(evaluate(browser, "inputEvents.some(e=>" + predicate + ")"));
            if (observed) break;
            Thread.sleep(10);
        } while (System.nanoTime() < deadline);
        System.out.println("EVENT " + name + " " + evaluate(browser, "JSON.stringify(inputEvents)"));
        check(name, observed);
    }

    private static void heldButton(Browser browser, String label, MouseButton button,
                                   int flags, int buttons, int buttonCode, int y) throws Exception {
        browser.sendMouseMove(90, y, 0).get(5, TimeUnit.SECONDS);
        clear(browser);
        browser.sendMousePress(100, y, button, 1, flags).get(5, TimeUnit.SECONDS);
        expect(browser, label + " press", "e.type==='mousedown'&&e.button===" + buttonCode
                + "&&e.buttons===" + buttons + "&&e.trusted");
        clear(browser);
        browser.sendMouseMove(120, y + 10, flags).get(5, TimeUnit.SECONDS);
        expect(browser, label + " held move", "e.type==='mousemove'&&e.x===120&&e.y==="
                + (y + 10) + "&&e.buttons===" + buttons + "&&e.trusted");
        clear(browser);
        browser.dispatch(MouseExited.newBuilder(Point.of(120, y + 10)).mouseModifiers(mouse(flags)).build())
                .get(5, TimeUnit.SECONDS);
        expect(browser, label + " held leave", "e.type==='mouseout'&&e.buttons===" + buttons + "&&e.trusted");
        clear(browser);
        browser.dispatch(MouseEntered.newBuilder(Point.of(130, y + 15)).mouseModifiers(mouse(flags)).build())
                .get(5, TimeUnit.SECONDS);
        expect(browser, label + " held enter", "e.type==='mouseover'&&e.buttons===" + buttons + "&&e.trusted");
        clear(browser);
        browser.sendMouseRelease(140, y + 20, button, 1, 0).get(5, TimeUnit.SECONDS);
        expect(browser, label + " release", "e.type==='mouseup'&&e.button===" + buttonCode
                + "&&e.buttons===0&&e.trusted");
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 2) throw new IllegalArgumentException("Requires host executable and an isolated scratch directory");
        Path work = Path.of(args[1]);
        Files.createDirectories(work);
        Path page = work.resolve("input.html");
        Files.writeString(page, PAGE);
        Browser browser = null;
        try {
            // Expected values come from pinned CEF 151 cef_event_flags_t; DOM buttons uses web standard bit encoding.
            check("CEF left button bit", EventModifiers.LEFT_BUTTON_DOWN == 16);
            check("CEF middle button bit", EventModifiers.MIDDLE_BUTTON_DOWN == 32);
            check("CEF right button bit", EventModifiers.RIGHT_BUTTON_DOWN == 64);
            check("keyboard modifier bits preserved", EventModifiers.SHIFT == 2
                    && EventModifiers.CONTROL == 4 && EventModifiers.ALT == 8 && EventModifiers.COMMAND == 128);
            int buttonMask = EventModifiers.LEFT_BUTTON_DOWN | EventModifiers.MIDDLE_BUTTON_DOWN
                    | EventModifiers.RIGHT_BUTTON_DOWN;
            check("keyboard location bits are not button bits", (buttonMask & ((1 << 9) | (1 << 10) | (1 << 11))) == 0);
            int raw = (1 << 9) | (1 << 10) | (1 << 11) | EventModifiers.ALT;
            BodyReader reader = new BodyReader(new BodyWriter().i32(raw).toBytes());
            check("raw protocol integer preserved", reader.i32() == raw && reader.remaining() == 0);
            CompletableFuture<Void> loaded = new CompletableFuture<>();
            browser = Browser.launch(BrowserOptions.builder().hostExecutable(Path.of(args[0]))
                    .runtimeDirectory(work.resolve("runtime")).instanceId("input")
                    .url(page.toUri().toString()).size(640, 480).deviceScaleFactor(1)
                    .listener(event -> { if (event instanceof BrowserEvent.LoadFinished) loaded.complete(null); }).build());
            loaded.get(30, TimeUnit.SECONDS);
            check("synthetic page loaded", "ready".equals(evaluate(browser, "document.getElementById('ready').textContent")));
            heldButton(browser, "left", MouseButton.LEFT, EventModifiers.LEFT_BUTTON_DOWN, 1, 0, 80);
            heldButton(browser, "middle", MouseButton.MIDDLE, EventModifiers.MIDDLE_BUTTON_DOWN, 4, 1, 160);
            heldButton(browser, "right", MouseButton.RIGHT, EventModifiers.RIGHT_BUTTON_DOWN, 2, 2, 240);
            clear(browser);
            browser.sendMouseMove(220, 300, buttonMask).get(5, TimeUnit.SECONDS);
            expect(browser, "combined held buttons", "e.type==='mousemove'&&e.x===220&&e.y===300&&e.buttons===7&&e.trusted");
            clear(browser);
            KeyModifiers keys = KeyModifiers.newBuilder().shiftDown(true).controlDown(true).altDown(true).metaDown(true).build();
            browser.dispatch(MouseExited.newBuilder(Point.of(220, 300)).build()).get(5, TimeUnit.SECONDS);
            clear(browser);
            browser.dispatch(MouseEntered.newBuilder(Point.of(240, 320)).mouseModifiers(mouse(EventModifiers.LEFT_BUTTON_DOWN))
                    .keyModifiers(keys).build()).get(5, TimeUnit.SECONDS);
            expect(browser, "typed keys combine with held button", "e.type==='mouseover'&&e.buttons===1&&e.shift&&e.control&&e.alt&&e.meta&&e.trusted");
            clear(browser);
            browser.sendMouseMove(260, 340, (1 << 9) | (1 << 10) | (1 << 11)).get(5, TimeUnit.SECONDS);
            expect(browser, "raw keyboard location bits stay unheld", "e.type==='mousemove'&&e.x===260&&e.y===340&&e.buttons===0&&e.trusted");
            clear(browser);
            browser.sendMouseMove(280, 360, 0).get(5, TimeUnit.SECONDS);
            expect(browser, "none clears held state", "e.type==='mousemove'&&e.x===280&&e.y===360&&e.buttons===0&&e.trusted");
        } catch (Throwable error) {
            failures++;
            error.printStackTrace(System.out);
        } finally {
            if (browser != null) browser.close();
        }
        System.out.println("CHECKS " + checks + " FAILURES " + failures);
        if (failures != 0) System.exit(1);
    }
}
