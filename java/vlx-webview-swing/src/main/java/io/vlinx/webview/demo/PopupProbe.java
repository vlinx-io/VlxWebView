package io.vlinx.webview.demo;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.MouseButton;
import io.vlinx.webview.swing.BrowserPanel;

import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import java.awt.Rectangle;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Diagnostic utility for popup overlays: clicks controls that trigger popups and logs whether CEF
 * emits off-screen popup callbacks.
 *
 * <pre>
 * java -cp target/classes -Dvlxwebview.host=&lt;path-to-vlxhost&gt; \
 *      io.vlinx.webview.demo.PopupProbe
 * </pre>
 *
 * <p>Useful for distinguishing host integration bugs from upstream CEF/Chromium behavior when
 * upgrading CEF versions. Without the macOS internal select popup patch, Chromium delegates
 * {@code <select>} dropdowns to a native OS menu that requires an attached {@code NSView} and
 * emits no off-screen popup callbacks, whereas Blink-drawn popups such as {@code <input type="date">}
 * always emit {@code OnPopupShow} / {@code OnPopupSize} / {@code PET_POPUP}.
 */
public final class PopupProbe {

    private static Browser browser;
    private static BrowserPanel panel;

    public static void main(String[] args) throws Exception {
        var host = BrowserOptions.defaultHostExecutable();
        if (host == null) {
            System.err.println("Host executable not found; specify via -Dvlxwebview.host=<path>");
            System.exit(2);
        }
        CompletableFuture<Void> loaded = new CompletableFuture<>();
        browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(host)
                .schemeHandler(PageAssets.SCHEME, PageAssets.handler())
                .url(PageAssets.INDEX_URL)
                .size(900, 640)
                .listener(event -> {
                    if (event instanceof BrowserEvent.LoadFinished finished
                            && finished.url().endsWith("index.html")) {
                        loaded.complete(null);
                    }
                })
                .build());

        JFrame frame = new JFrame("Popup Probe");
        loaded.get(30, TimeUnit.SECONDS);
        SwingUtilities.invokeAndWait(() -> {
            panel = new BrowserPanel(browser);
            frame.setContentPane(panel);
            frame.pack();
            DemoScreen.place(frame);
            frame.setVisible(true);
            panel.requestFocusInWindow();
            panel.start();
        });
        Thread.sleep(1500);

        probe("<select> dropdown", "picker", true);
        probe("Date picker", "day", false);

        SwingUtilities.invokeAndWait(() -> {
            panel.close();
            frame.dispose();
        });
        browser.close();
        System.exit(0);
    }

    /**
     * Clicks a control and checks within two seconds whether CEF reported a popup layer.
     *
     * @param clickCenter {@code true} to click the center of the element, or {@code false} to click
     *                    near the right edge (required for the calendar icon on date inputs)
     */
    private static void probe(String what, String elementId, boolean clickCenter) throws Exception {
        Rectangle rect = rectOf(elementId);
        int x = clickCenter ? rect.x + rect.width / 2 : rect.x + rect.width - 10;
        int y = rect.y + rect.height / 2;
        browser.sendMouseMove(x, y, 0).get(3, TimeUnit.SECONDS);
        browser.sendMousePress(x, y, MouseButton.LEFT, 1, 0).get(3, TimeUnit.SECONDS);
        browser.sendMouseRelease(x, y, MouseButton.LEFT, 1, 0).get(3, TimeUnit.SECONDS);
        Thread.sleep(2000);

        var popup = browser.popup();
        System.out.printf("%s: %s%n", what,
                popup.readyToPaint()
                        ? "popup active, bounds " + popup.bounds() + ", pixels "
                                + popup.frames().width() + "x" + popup.frames().height()
                        : "no callback received (visible=" + popup.visible() + ")");
        if (popup.visible()) {
            // Press Esc to dismiss the popup before probing the next control.
            browser.sendKey(io.vlinx.webview.KeyEventKind.RAW_KEY_DOWN, 0x1B, 53, 0,
                    (char) 27, (char) 27).get(3, TimeUnit.SECONDS);
            Thread.sleep(500);
        }
    }

    private static Rectangle rectOf(String id) throws Exception {
        String[] parts = String.valueOf(
                browser.executeJavaScript("window.__vlxRect('" + id + "')")
                        .get(10, TimeUnit.SECONDS)).split(",");
        return new Rectangle(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]),
                Integer.parseInt(parts[2]), Integer.parseInt(parts[3]));
    }
}
