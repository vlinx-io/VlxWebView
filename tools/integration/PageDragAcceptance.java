package io.vlinx.webview.integration;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.MouseButton;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * HTML5 drag and drop inside a page, off-screen, with synthetic mouse input: a draggable element dragged onto a drop
 * zone delivers dragstart, drop with the data set in dragstart, and dragend; with drag and drop disabled the drag is
 * cancelled (no drop), enabled again it works. Then the same through the Swing and JavaFX views' DragAndDrop
 * enable / disable / isEnabled (the views are created but not shown).
 */
public final class PageDragAcceptance {
    private static int checks;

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

    private static final String PAGE = "data:text/html,<body%20style=margin:0>"
            + "<div%20id=src%20draggable=true%20style=position:absolute;left:10px;top:10px;width:80px;height:40px;background:%23ccc>drag</div>"
            + "<div%20id=dst%20style=position:absolute;left:200px;top:10px;width:120px;height:80px;background:%239cf>drop</div>"
            + "<script>window.log=[];"
            + "src.addEventListener('dragstart',e=>{e.dataTransfer.setData('text/plain','hello');log.push('dragstart')});"
            + "dst.addEventListener('dragover',e=>e.preventDefault());"
            + "dst.addEventListener('drop',e=>{e.preventDefault();log.push('drop:'+e.dataTransfer.getData('text/plain'))});"
            + "src.addEventListener('dragend',e=>log.push('dragend'));</script>";

    private static String log(Browser browser) {
        Object value = browser.mainFrame().orElseThrow().executeJavaScript("log.join(',')");
        return String.valueOf(value);
    }

    /** Press on the source, move over to the drop zone in steps, release there; return the page log. */
    private static String drag(Browser browser) throws Exception {
        browser.navigation().loadUrlAndWait(PAGE);
        browser.sendMouseMove(40, 30, 0).get(5, TimeUnit.SECONDS);
        browser.sendMousePress(40, 30, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
        int held = io.vlinx.webview.EventModifiers.LEFT_BUTTON_DOWN;   // the button stays down while dragging
        for (int x = 50; x <= 250; x += 20) {
            browser.sendMouseMove(x, 40, held).get(5, TimeUnit.SECONDS);
            Thread.sleep(30);
        }
        browser.sendMouseMove(250, 50, held).get(5, TimeUnit.SECONDS);
        Thread.sleep(100);
        browser.sendMouseRelease(250, 50, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
        waitFor(() -> log(browser).contains("dragend") || log(browser).contains("drop"), 3000);
        Thread.sleep(300);
        return log(browser);
    }

    public static void main(String[] args) throws Exception {
        Browser browser = Browser.launch(BrowserOptions.builder().hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(400, 200).build());
        try {
            String enabled = drag(browser);
            System.out.println("OBSERVED enabled: " + enabled);
            check("dragging the element onto the drop zone: dragstart, drop with the data, dragend",
                    enabled.contains("dragstart") && enabled.contains("drop:hello") && enabled.contains("dragend"));

            browser.setDragAndDropEnabled(false).get(5, TimeUnit.SECONDS);
            String disabled = drag(browser);
            System.out.println("OBSERVED disabled: " + disabled);
            check("drag and drop disabled: the drag is cancelled, nothing is dropped", !disabled.contains("drop:"));

            browser.setDragAndDropEnabled(true).get(5, TimeUnit.SECONDS);
            check("enabled again: it drops again", drag(browser).contains("drop:hello"));

            // Swing view
            io.vlinx.webview.swing.BrowserView swing = io.vlinx.webview.swing.BrowserView.newInstance(browser);
            var swingDnd = swing.dragAndDrop();
            onEdt(() -> { swing.setSize(400, 200); swing.doLayout(); });   // not shown: lay the view out at the browser's size
            Thread.sleep(500);
            System.out.println("OBSERVED browser size with the Swing view: " + browser.frameBuffer().logicalWidth() + "x" + browser.frameBuffer().logicalHeight());
            onEdt(() -> swingDnd.disable());
            check("the Swing view keeps the browser at 400x200 (so the drags below hit the page)", browser.frameBuffer().logicalWidth() == 400);
            check("Swing DragAndDrop.disable(): isEnabled false and the page drag is cancelled",
                    !swingDnd.isEnabled() && settle() && !drag(browser).contains("drop:"));
            onEdt(() -> swingDnd.enable());
            check("Swing DragAndDrop.enable(): isEnabled true and the page drag drops", swingDnd.isEnabled() && settle()
                    && drag(browser).contains("drop:hello"));

            // JavaFX view
            CompletableFuture<Void> started = new CompletableFuture<>();
            javafx.application.Platform.startup(() -> started.complete(null));
            started.get(10, TimeUnit.SECONDS);
            javafx.application.Platform.setImplicitExit(false);
            CompletableFuture<io.vlinx.webview.javafx.BrowserView> fxView = new CompletableFuture<>();
            javafx.application.Platform.runLater(() -> fxView.complete(io.vlinx.webview.javafx.BrowserView.newInstance(browser)));
            var fx = fxView.get(10, TimeUnit.SECONDS);
            var fxDnd = fx.dragAndDrop();
            onFx(() -> fx.resize(400, 200));   // not shown: keep the browser's size
            Thread.sleep(500);
            System.out.println("OBSERVED browser size with the JavaFX view: " + browser.frameBuffer().logicalWidth() + "x" + browser.frameBuffer().logicalHeight());
            onFx(fxDnd::disable);
            check("the JavaFX view keeps the browser at 400x200", browser.frameBuffer().logicalWidth() == 400);
            check("JavaFX DragAndDrop.disable(): isEnabled false and the page drag is cancelled",
                    !fxDnd.isEnabled() && settle() && !drag(browser).contains("drop:"));
            onFx(fxDnd::enable);
            check("JavaFX DragAndDrop.enable(): isEnabled true and the page drag drops", fxDnd.isEnabled() && settle()
                    && drag(browser).contains("drop:hello"));
        } finally {
            browser.close();
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
        System.exit(0);
    }

    private static boolean settle() throws InterruptedException {
        Thread.sleep(200);
        return true;
    }

    private static void onEdt(Runnable action) throws Exception {
        javax.swing.SwingUtilities.invokeAndWait(action);
    }

    private static void onFx(Runnable action) throws Exception {
        CompletableFuture<Void> done = new CompletableFuture<>();
        javafx.application.Platform.runLater(() -> { action.run(); done.complete(null); });
        done.get(10, TimeUnit.SECONDS);
    }
}
