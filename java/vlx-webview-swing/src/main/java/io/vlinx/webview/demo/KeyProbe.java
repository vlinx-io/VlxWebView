package io.vlinx.webview.demo;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.swing.BrowserPanel;

import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Keyboard diagnostic probe: sends individual keystrokes and prints the exact {@code KeyboardEvent}
 * properties observed by the DOM.
 *
 * <p>Useful for verifying that {@code windows_key_code} and {@code native_key_code} values reach
 * the renderer intact alongside character text events.
 *
 * <pre>
 * java -cp target/classes -Dvlxwebview.host=&lt;path-to-vlxhost&gt; \
 *      io.vlinx.webview.demo.KeyProbe
 * </pre>
 */
public final class KeyProbe {

    private static final Path WORK_DIR =
            Path.of(System.getProperty("user.home"), "Temp", "vlx-webview-key-probe");

    public static void main(String[] args) throws Exception {
        Path host = BrowserOptions.defaultHostExecutable();
        Path page = KeyPage.write(WORK_DIR);

        CompletableFuture<Void> loaded = new CompletableFuture<>();
        Browser browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(host)
                .url(page.toUri().toString())
                .size(900, 620)
                .listener(event -> {
                    if (event instanceof BrowserEvent.LoadFinished) {
                        loaded.complete(null);
                    }
                })
                .build());

        JFrame frame = new JFrame("VlxWebView Keyboard Probe");
        BrowserPanel[] holder = new BrowserPanel[1];
        try {
            loaded.get(30, TimeUnit.SECONDS);
            SwingUtilities.invokeAndWait(() -> {
                holder[0] = new BrowserPanel(browser);
                frame.setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
                frame.add(holder[0]);
                frame.pack();
                DemoScreen.place(frame);
                frame.setVisible(true);
                holder[0].start();
                holder[0].requestFocusInWindow();
            });
            Thread.sleep(800);
            Keyboard keyboard = Keyboard.forComponent(holder[0]);
            browser.executeJavaScript("document.getElementById('one').focus(); ''")
                    .get(5, TimeUnit.SECONDS);

            probe(browser, keyboard, "Key a", new Keyboard.Stroke(KeyEvent.VK_A, 'a', 0));
            probe(browser, keyboard, "Backspace",
                    new Keyboard.Stroke(KeyEvent.VK_BACK_SPACE, KeyEvent.CHAR_UNDEFINED, 0));
            probe(browser, keyboard, "ArrowLeft",
                    new Keyboard.Stroke(KeyEvent.VK_LEFT, KeyEvent.CHAR_UNDEFINED, 0));
            probe(browser, keyboard, "Home",
                    new Keyboard.Stroke(KeyEvent.VK_HOME, KeyEvent.CHAR_UNDEFINED, 0));
            probe(browser, keyboard, "Tab",
                    new Keyboard.Stroke(KeyEvent.VK_TAB, KeyEvent.CHAR_UNDEFINED, 0));
            probe(browser, keyboard, "Cmd+A", new Keyboard.Stroke(KeyEvent.VK_A,
                    KeyEvent.CHAR_UNDEFINED, InputEvent.META_DOWN_MASK));
        } finally {
            SwingUtilities.invokeAndWait(() -> {
                if (holder[0] != null) {
                    holder[0].close();
                }
                frame.dispose();
            });
            browser.close();
        }
    }

    private static void probe(Browser browser, Keyboard keyboard, String label,
                              Keyboard.Stroke stroke) throws Exception {
        browser.executeJavaScript("window.probe = null; ''").get(5, TimeUnit.SECONDS);
        browser.executeJavaScript(
                "if (!window.probeHooked) { window.probeHooked = true;"
                        + "document.addEventListener('keydown', function (e) {"
                        + "  window.probe = e.key + ' | code=' + (e.code||'(empty)')"
                        + "    + ' | keyCode=' + e.keyCode + ' | defaultPrevented=' + e.defaultPrevented;"
                        + "}); } ''").get(5, TimeUnit.SECONDS);
        keyboard.stroke(stroke);
        Thread.sleep(200);
        Object seen = browser.executeJavaScript("window.probe").get(5, TimeUnit.SECONDS);
        Object value = browser.executeJavaScript("document.getElementById('one').value")
                .get(5, TimeUnit.SECONDS);
        Object caret = browser.executeJavaScript("document.getElementById('one').selectionStart")
                .get(5, TimeUnit.SECONDS);
        Object active = browser.executeJavaScript("document.activeElement.id").get(5, TimeUnit.SECONDS);
        System.out.printf("%-10s page received %s%n           afterward value=\"%s\" caret=%s active=%s%n",
                label, seen, value, caret, active);
    }
}
