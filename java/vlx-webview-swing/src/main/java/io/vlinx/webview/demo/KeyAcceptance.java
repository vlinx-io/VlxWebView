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
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Keyboard input acceptance suite covering five core scenarios on {@link BrowserPanel}.
 *
 * <pre>
 * java -cp target/classes -Dvlxwebview.host=&lt;path-to-vlxhost&gt; \
 *      io.vlinx.webview.demo.KeyAcceptance
 * </pre>
 *
 * <p>Opens a real window because keyboard routing relies on Swing focus and event dispatch.
 * Placed on a secondary display by default; override with {@code -Dvlxwebview.screen=<screen-id>}.
 *
 * <p>Uses synthetic Swing key events by default (requiring no OS permissions); pass
 * {@code -Dvlxwebview.robot} to inject OS-level key events via {@link java.awt.Robot}
 * (requires macOS Accessibility permissions). See {@link Keyboard} for details.
 *
 * <p>Exits with 0 if all checks pass, or 1 if any check fails.
 */
public final class KeyAcceptance {

    private static final Path WORK_DIR =
            Path.of(System.getProperty("user.home"), "Temp", "vlx-webview-key-acceptance");
    private static final List<String> failures = new ArrayList<>();

    private static Browser browser;
    private static BrowserPanel panel;
    private static Keyboard keyboard;

    public static void main(String[] args) throws Exception {
        Path host = BrowserOptions.defaultHostExecutable();
        if (host == null) {
            System.err.println("Host executable not found; specify via -Dvlxwebview.host=<path>");
            System.exit(2);
        }
        Path page = KeyPage.write(WORK_DIR);
        DemoScreen.printScreens();

        CompletableFuture<Void> loaded = new CompletableFuture<>();
        browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(host)
                .url(page.toUri().toString())
                .size(900, 620)
                .listener(event -> {
                    if (event instanceof BrowserEvent.LoadFinished) {
                        loaded.complete(null);
                    }
                })
                .build());

        JFrame frame = new JFrame("VlxWebView Keyboard Acceptance");
        try {
            loaded.get(30, TimeUnit.SECONDS);
            openWindow(frame);
            keyboard = Keyboard.forComponent(panel);
            System.out.println("Input mode: " + (keyboard.usingRobot() ? "Robot OS keystrokes" : "Synthetic Swing events"));
            if (keyboard.usingRobot() && !frame.isActive()) {
                // Robot injects global OS keystrokes (including Cmd+A / Cmd+V) into whichever window is active;
                // abort immediately if our test frame does not hold foreground focus.
                System.err.println("Test window does not hold foreground focus; aborting Robot mode to avoid typing into other apps.");
                System.err.println("Bring the window to the front and retry, or omit -Dvlxwebview.robot to use synthetic events.");
                System.exit(3);
            }

            focusField("one");

            checkLettersAndDigits();
            checkEditingKeys();
            checkShift();
            checkClipboardShortcuts();
            checkTab();
            reportKeyFields();
        } finally {
            SwingUtilities.invokeAndWait(() -> {
                if (panel != null) {
                    panel.close();
                }
                frame.dispose();
            });
            browser.close();
        }

        System.out.println();
        if (failures.isEmpty()) {
            System.out.println("All five keyboard acceptance categories passed");
            System.exit(0);
        }
        System.out.println("Failed checks (" + failures.size() + "):");
        failures.forEach(item -> System.out.println("  - " + item));
        System.exit(1);
    }

    private static void openWindow(JFrame frame) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            panel = new BrowserPanel(browser);
            frame.setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
            frame.add(panel);
            frame.pack();
            DemoScreen.place(frame);
            frame.setVisible(true);
            frame.toFront();
            frame.requestFocus();
            panel.start();
            panel.requestFocusInWindow();
        });
        // Allow time for window display, Swing focus acquisition, and host focus notification.
        Thread.sleep(800);
    }

    // ---------------------------------------------------------------- Five Acceptance Categories

    /** Category 1: Letters and digits arrive intact and in order. */
    private static void checkLettersAndDigits() throws Exception {
        System.out.println("\n1. Letters and digits");
        keyboard.type("Hello123");
        reportValue("Typed Hello123; input value is ", "one", "Hello123");
    }

    /** Category 2: Backspace, arrow keys, Home/End, and Enter. */
    private static void checkEditingKeys() throws Exception {
        System.out.println("\n2. Backspace, arrow keys, Home/End, and Enter");

        for (int i = 0; i < 3; i++) {
            keyboard.stroke(KeyEvent.VK_BACK_SPACE, 0);
        }
        reportValue("Pressed Backspace 3 times; remaining text is ", "one", "Hello");

        keyboard.stroke(KeyEvent.VK_HOME, 0);
        reportCaret("Caret after Home: ", "one", 0);

        keyboard.stroke(KeyEvent.VK_END, 0);
        reportCaret("Caret after End: ", "one", 5);

        keyboard.stroke(KeyEvent.VK_LEFT, 0);
        keyboard.stroke(KeyEvent.VK_LEFT, 0);
        reportCaret("Caret after 2x Left Arrow: ", "one", 3);

        keyboard.stroke(KeyEvent.VK_RIGHT, 0);
        reportCaret("Caret after 1x Right Arrow: ", "one", 4);

        // Verify Enter inserts a newline inside a multiline textarea.
        focusField("many");
        keyboard.type("ab");
        keyboard.stroke(KeyEvent.VK_ENTER, 0);
        keyboard.type("cd");
        reportValue("Typed 'ab', Enter, 'cd' in textarea; got ", "many", "ab\ncd");
    }

    /** Category 3: Shift for uppercase letters and Shift+Arrow for text selection. */
    private static void checkShift() throws Exception {
        System.out.println("\n3. Shift modifier");

        focusField("one");
        clearField("one");
        keyboard.type("ABc");
        reportValue("Shift-typed uppercase letters; got ", "one", "ABc");

        keyboard.stroke(KeyEvent.VK_LEFT, InputEvent.SHIFT_DOWN_MASK);
        keyboard.stroke(KeyEvent.VK_LEFT, InputEvent.SHIFT_DOWN_MASK);
        boolean selected = waitFor(selectionExpression("one"), "Bc");
        report("Shift + 2x Left Arrow selected " + quote(selection("one")), selected);
    }

    /** Category 4: Select All, Copy, and Paste shortcuts (Command on macOS). */
    private static void checkClipboardShortcuts() throws Exception {
        System.out.println("\n4. Command clipboard shortcuts");

        focusField("one");
        keyboard.stroke(KeyEvent.VK_A, InputEvent.META_DOWN_MASK);
        boolean selectedAll = waitFor(selectionExpression("one"), "ABc");
        report("Cmd+A selected all: " + quote(selection("one")), selectedAll);

        keyboard.stroke(KeyEvent.VK_C, InputEvent.META_DOWN_MASK);
        focusField("many");
        clearField("many");
        keyboard.stroke(KeyEvent.VK_V, InputEvent.META_DOWN_MASK);
        reportValue("Cmd+C copy and Cmd+V paste into textarea yielded ", "many", "ABc");

        // Cmd+C must not insert a literal 'c' character while Command is held.
        report("Cmd shortcut did not type extra characters (single-line input remains " + quote(value("one")) + ")",
                "ABc".equals(value("one")));
    }

    /** Category 5: Tab moves focus across DOM elements rather than Swing components. */
    private static void checkTab() throws Exception {
        System.out.println("\n5. Tab focus traversal");

        focusField("one");
        keyboard.stroke(KeyEvent.VK_TAB, 0);
        boolean toTextarea = waitFor("document.activeElement.id", "many");
        report("Pressing Tab from single-line input moved focus to " + activeElement(), toTextarea);

        keyboard.stroke(KeyEvent.VK_TAB, 0);
        boolean toButton = waitFor("document.activeElement.id", "btn1");
        report("Pressing Tab again moved focus to " + activeElement(), toButton);

        report("BrowserPanel disables Swing focus traversal keys so Tab reaches the web page",
                !panel.getFocusTraversalKeysEnabled());
    }

    /** Diagnostic note logging DOM KeyboardEvent.key and KeyboardEvent.code fields. */
    private static void reportKeyFields() throws Exception {
        System.out.println("\nDiagnostic: DOM KeyboardEvent key/code fields");
        focusField("one");
        keyboard.stroke(KeyEvent.VK_LEFT, 0);
        Thread.sleep(200);
        Object last = browser.executeJavaScript(
                "(function(){var e=window.log.filter(function(x){return x.type==='keydown'}).pop()||{};"
                        + "return e.key + ' / ' + (e.code||'(empty)');})()").get(10, TimeUnit.SECONDS);
        System.out.println("      Left Arrow keydown received key/code = " + last);
        System.out.println("      Accurate key/code/keyCode requires populating native_key_code on macOS.");
    }

    // ---------------------------------------------------------------- Page Helpers

    private static void focusField(String id) throws Exception {
        browser.executeJavaScript("document.getElementById('" + id + "').focus(); ''")
                .get(10, TimeUnit.SECONDS);
        Thread.sleep(60);
    }

    private static void clearField(String id) throws Exception {
        browser.executeJavaScript("document.getElementById('" + id + "').value = ''; ''")
                .get(10, TimeUnit.SECONDS);
    }

    private static String value(String id) throws Exception {
        Object result = browser.executeJavaScript("document.getElementById('" + id + "').value")
                .get(10, TimeUnit.SECONDS);
        return String.valueOf(result);
    }

    private static int caret(String id) throws Exception {
        Object result = browser.executeJavaScript(
                "document.getElementById('" + id + "').selectionStart").get(10, TimeUnit.SECONDS);
        return ((Number) result).intValue();
    }

    private static String selection(String id) throws Exception {
        Object result = browser.executeJavaScript(selectionExpression(id)).get(10, TimeUnit.SECONDS);
        return String.valueOf(result);
    }

    private static String activeElement() throws Exception {
        return String.valueOf(browser.executeJavaScript("document.activeElement.id")
                .get(10, TimeUnit.SECONDS));
    }

    private static String selectionExpression(String id) {
        return "(function(){var e=document.getElementById('" + id + "');"
                + "return e.value.substring(e.selectionStart, e.selectionEnd);})()";
    }

    /** Polls a DOM JavaScript expression until it matches {@code expected} or times out after 5 seconds. */
    private static boolean waitFor(String expression, String expected) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            Object result = browser.executeJavaScript(expression).get(10, TimeUnit.SECONDS);
            if (expected.equals(String.valueOf(result))) {
                return true;
            }
            Thread.sleep(50);
        }
        return false;
    }

    /** Waits for the expected input value first, then reads and logs the post-wait value. */
    private static void reportValue(String prefix, String id, String expected) throws Exception {
        boolean passed = waitForValue(id, expected);
        report(prefix + quote(value(id)), passed);
    }

    /** Waits for the expected caret offset first, then reads and logs the post-wait offset. */
    private static void reportCaret(String prefix, String id, int expected) throws Exception {
        boolean passed = waitForCaret(id, expected);
        report(prefix + caret(id), passed);
    }

    private static boolean waitForValue(String id, String expected) throws Exception {
        return waitFor("document.getElementById('" + id + "').value", expected);
    }

    private static boolean waitForCaret(String id, int expected) throws Exception {
        return waitFor("document.getElementById('" + id + "').selectionStart",
                String.valueOf(expected));
    }

    private static String quote(String text) {
        return "\"" + text.replace("\n", "\\n") + "\"";
    }

    private static void report(String description, boolean passed) {
        System.out.println((passed ? "  [PASS] " : "  [FAIL] ") + description);
        if (!passed) {
            failures.add(description);
        }
    }
}
