package io.vlinx.webview.integration;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.EventModifiers;
import io.vlinx.webview.MouseButton;
import io.vlinx.webview.swt.BrowserView;
import io.vlinx.webview.swt.DragAndDrop;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;

/**
 * SWT BrowserView.dragAndDrop(): its enable / disable / isEnabled control HTML5 drag and drop inside the page (a drag
 * done with synthetic mouse input). The shell is never opened. Run with -XstartOnFirstThread.
 */
public final class SwtPageDragAcceptance {
    private static int checks;
    private static Display display;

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

    private static String drag(Browser browser) throws Exception {
        browser.navigation().loadUrlAndWait(PAGE);
        browser.sendMouseMove(40, 30, 0).get(5, TimeUnit.SECONDS);
        browser.sendMousePress(40, 30, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
        for (int x = 50; x <= 250; x += 20) {
            browser.sendMouseMove(x, 40, EventModifiers.LEFT_BUTTON_DOWN).get(5, TimeUnit.SECONDS);
            Thread.sleep(30);
        }
        browser.sendMouseMove(250, 50, EventModifiers.LEFT_BUTTON_DOWN).get(5, TimeUnit.SECONDS);
        Thread.sleep(100);
        browser.sendMouseRelease(250, 50, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
        waitFor(() -> log(browser).contains("dragend") || log(browser).contains("drop"), 3000);
        Thread.sleep(300);
        return log(browser);
    }

    private static void run(Browser browser, BrowserView view) throws Exception {
        display.syncExec(() -> view.setSize(400, 200));
        check("the view keeps the browser at 400x200", waitFor(() -> browser.frameBuffer().logicalWidth() == 400, 5000));
        DragAndDrop[] dnd = new DragAndDrop[1];
        display.syncExec(() -> dnd[0] = view.dragAndDrop());
        boolean[] enabled = new boolean[1];
        check("on by default: the page drag drops", drag(browser).contains("drop:hello"));
        display.syncExec(() -> { dnd[0].disable(); enabled[0] = dnd[0].isEnabled(); });
        Thread.sleep(200);
        String off = drag(browser);
        System.out.println("OBSERVED disabled: " + off);
        check("SWT DragAndDrop.disable(): isEnabled false and the page drag is cancelled", !enabled[0] && !off.contains("drop:"));
        display.syncExec(() -> { dnd[0].enable(); enabled[0] = dnd[0].isEnabled(); });
        Thread.sleep(200);
        check("SWT DragAndDrop.enable(): isEnabled true and the page drag drops", enabled[0] && drag(browser).contains("drop:hello"));
    }

    public static void main(String[] args) throws Exception {
        display = new Display();
        Browser browser = Browser.launch(BrowserOptions.builder().hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(400, 200).build());
        Shell shell = new Shell(display);
        shell.setLayout(null);
        BrowserView view = BrowserView.newInstance(shell, browser);
        CompletableFuture<Void> done = new CompletableFuture<>();
        Thread worker = new Thread(() -> {
            try { run(browser, view); done.complete(null); } catch (Throwable e) { done.completeExceptionally(e); } finally { display.wake(); }
        }, "test");
        worker.start();
        while (!done.isDone()) {
            if (!display.readAndDispatch()) display.sleep();
        }
        shell.dispose();
        browser.close();
        display.dispose();
        try {
            done.get();
        } catch (java.util.concurrent.ExecutionException e) {
            e.getCause().printStackTrace();
            System.exit(1);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
        System.exit(0);
    }
}
