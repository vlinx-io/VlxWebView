package io.vlinx.webview.integration;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.MouseButton;
import io.vlinx.webview.browser.callback.SelectColorCallback;
import io.vlinx.webview.ui.Color;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

/**
 * SelectColorCallback: a click on &lt;input type=color&gt; (and the input's showPicker()) asks the callback with the
 * input's current colour as defaultColor; select(color) puts it into the input and fires input then change;
 * cancel() and a throwing callback leave the input unchanged with no events; showDialog() opens the engine's own
 * colour popup; a disabled input does not ask; with the callback removed the engine's own popup opens again.
 */
public final class SelectColorAcceptance {
    private static int checks;
    private static Browser browser;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static boolean waitFor(BooleanSupplier condition, long millis) throws InterruptedException {
        long deadline = System.currentTimeMillis() + millis;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) return true;
            Thread.sleep(50);
        }
        return condition.getAsBoolean();
    }

    private static String js(String code) {
        return String.valueOf((Object) browser.mainFrame().orElseThrow().executeJavaScript(code));
    }

    private static void load() {
        browser.navigation().loadUrlAndWait("data:text/html,<body style=margin:0>"
                + "<input id=c type=color value=%23112233 style='display:block;width:200px;height:40px'>"
                + "<button id=p style='display:block;width:200px;height:40px' onclick='c.showPicker()'>picker</button>"
                + "<input id=d type=color disabled value=%23000000 style='display:block;width:200px;height:40px'>"
                + "<script>window.ev=[];c.addEventListener('input',()=>ev.push('input'));c.addEventListener('change',()=>ev.push('change'))</script>");
    }

    private static void click(int y) throws Exception {
        browser.sendMouseMove(60, y, 0).get(5, TimeUnit.SECONDS);
        browser.sendMousePress(60, y, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
        browser.sendMouseRelease(60, y, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
    }

    public static void main(String[] args) throws Exception {
        browser = Browser.launch(BrowserOptions.builder().hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(300, 200).build());
        AtomicBoolean popupShown = new AtomicBoolean();
        browser.addListener(event -> {
            if (event instanceof BrowserEvent.PopupVisibilityChanged p && p.visible()) popupShown.set(true);
        });
        try {
            AtomicReference<SelectColorCallback.Params> asked = new AtomicReference<>();
            AtomicInteger askCount = new AtomicInteger();
            browser.set(SelectColorCallback.class, (params, action) -> {
                asked.set(params);
                askCount.incrementAndGet();
                action.select(Color.rgb(1, 0, 0));
            });
            load();
            click(20);
            check("clicking the colour input asks the callback with the current colour as defaultColor",
                    waitFor(() -> asked.get() != null, 5000) && asked.get().defaultColor().toHexRGB().equals("#112233"));
            check("select(red): the input holds #ff0000 and got input then change",
                    waitFor(() -> js("c.value").equals("#ff0000"), 5000) && waitFor(() -> js("ev.join(',')").equals("input,change"), 3000));
            check("the engine's own colour popup did not open", !popupShown.get());

            browser.set(SelectColorCallback.class, (params, action) -> { askCount.incrementAndGet(); action.cancel(); });
            load();
            int before = askCount.get();
            click(20);
            check("cancel(): asked, the input keeps its value, no events", waitFor(() -> askCount.get() > before, 5000)
                    && sleepThen(800, () -> js("c.value + '|' + ev.join(',')").equals("#112233|")));

            browser.set(SelectColorCallback.class, (params, action) -> { askCount.incrementAndGet(); throw new IllegalStateException("boom"); });
            load();
            int beforeThrow = askCount.get();
            click(20);
            check("a throwing callback counts as cancel", waitFor(() -> askCount.get() > beforeThrow, 5000)
                    && sleepThen(800, () -> js("c.value + '|' + ev.join(',')").equals("#112233|")));

            browser.set(SelectColorCallback.class, (params, action) -> { askCount.incrementAndGet(); action.select(Color.rgb(0, 0.5f, 1)); });
            load();
            click(60);
            check("the input's showPicker() (from a button click) asks too; the chosen colour lands in the input",
                    waitFor(() -> js("c.value").equals("#0080ff"), 5000));

            int beforeDisabled = askCount.get();
            click(100);
            check("a disabled colour input does not ask", sleepThen(800, () -> askCount.get() == beforeDisabled));

            popupShown.set(false);
            browser.set(SelectColorCallback.class, (params, action) -> action.showDialog());
            load();
            click(20);
            check("showDialog(): the engine's own colour popup opens", waitFor(popupShown::get, 5000));

            browser.remove(SelectColorCallback.class);
            popupShown.set(false);
            load();
            int beforeRemoved = askCount.get();
            click(20);
            check("callback removed: not asked, the engine's own popup opens as before",
                    waitFor(popupShown::get, 5000) && askCount.get() == beforeRemoved);
        } finally {
            browser.close();
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }

    private static boolean sleepThen(long millis, BooleanSupplier condition) throws InterruptedException {
        Thread.sleep(millis);
        return condition.getAsBoolean();
    }
}
