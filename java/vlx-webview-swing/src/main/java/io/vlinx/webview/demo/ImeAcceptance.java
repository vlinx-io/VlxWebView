package io.vlinx.webview.demo;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.ime.CompositionRange;
import io.vlinx.webview.ime.CompositionUnderline;
import io.vlinx.webview.ime.TextRange;
import io.vlinx.webview.swing.BrowserPanel;

import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import java.awt.Point;
import java.awt.Rectangle;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Input method (IME) acceptance suite for the Swing {@link BrowserPanel}.
 *
 * <pre>
 * java -cp target/classes -Dvlxwebview.host=&lt;path-to-vlxhost&gt; \
 *      io.vlinx.webview.demo.ImeAcceptance
 * </pre>
 *
 * <h2>Scope</h2>
 *
 * <p>End-to-end IME handling spans two stages: <b>OS IME to Swing</b>, and <b>Swing/Core to CEF</b>.
 * This automated suite verifies the second stage thoroughly by invoking {@code imeSetComposition},
 * {@code imeCommitText}, {@code imeCancelComposition}, and {@code imeFinishComposing}, checking
 * DOM composition events, input values, and round-trip caret bounds.
 *
 * <p><b>The OS IME to Swing stage requires manual verification with a real CJK input method</b>,
 * because AWT input method event delivery from the OS cannot be triggered without live OS IME interaction.
 * A four-item manual verification checklist is printed at the end of the run.
 *
 * <p>Exits with 0 if all automated checks pass, or 1 if any check fails.
 */
public final class ImeAcceptance {

    private static final Path WORK_DIR =
            Path.of(System.getProperty("user.home"), "Temp", "vlx-webview-ime-acceptance");
    private static final List<String> failures = new ArrayList<>();

    private static Browser browser;
    private static BrowserPanel panel;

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

        JFrame frame = new JFrame("VlxWebView IME Acceptance");
        try {
            loaded.get(30, TimeUnit.SECONDS);
            openWindow(frame);
            focusField("one");

            checkInputMethodClient();
            checkComposition();
            checkCommit();
            checkCancel();
            checkFinishComposing();
            checkCaretPosition();
            printManualChecklist();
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
            System.out.println("All automated IME checks passed");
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
            panel.start();
            panel.requestFocusInWindow();
        });
        Thread.sleep(800);
    }

    /**
     * Precondition: the panel must expose an AWT input method client so the OS recognizes it as an IME target.
     */
    private static void checkInputMethodClient() throws Exception {
        System.out.println("\nPrecondition: BrowserPanel acts as an AWT input method target");
        report("getInputMethodRequests() returns non-null", panel.getInputMethodRequests() != null);
        report("Input method listener is registered", panel.getInputMethodListeners().length > 0);
    }

    /** Check 1: Pre-edit composition string renders in the page and dispatches compositionstart/compositionupdate. */
    private static void checkComposition() throws Exception {
        System.out.println("\nCheck 1: Pre-edit composition string appears in page");
        setComposition("nihao");
        reportValue("Set pre-edit composition 'nihao'; input displays ", "one", "nihao");
        report("Page received compositionstart: " + quote(compositionLog()),
                waitFor(compositionExpression(), "compositionstart,compositionupdate:nihao"));
        Object composing = browser.executeJavaScript(
                "!!document.querySelector('#one:not(:placeholder-shown)')").get(10, TimeUnit.SECONDS);
        System.out.println("      (input non-empty: " + composing + ")");
    }

    /** Check 2: Committing text inserts final characters into the input and ends composition. */
    private static void checkCommit() throws Exception {
        System.out.println("\nCheck 2: Commit text");
        browser.imeCommitText("\u4f60\u597d", TextRange.NONE, 0).get(10, TimeUnit.SECONDS);
        reportValue("Committed CJK text; input value is ", "one", "\u4f60\u597d");
        report("Page received compositionend", waitFor(
                "window.composition.filter(function(e){return e.type==='compositionend'}).length > 0",
                "true"));
    }

    /** Check 3: Canceling composition leaves no residual pre-edit characters in the input. */
    private static void checkCancel() throws Exception {
        System.out.println("\nCheck 3: Cancel composition");
        setComposition("abc");
        reportValue("Set temporary pre-edit composition; input value is ", "one", "\u4f60\u597dabc");
        browser.imeCancelComposition().get(10, TimeUnit.SECONDS);
        boolean cleared = waitForValue("one", "\u4f60\u597d");
        report("After cancel, input reverted to " + quote(value("one")) + " with no residue", cleared);
    }

    /** Check 4: Finishing composition in place commits the active pre-edit string as-is. */
    private static void checkFinishComposing() throws Exception {
        System.out.println("\nCheck 4: Finish composition in place");
        setComposition("xy");
        browser.imeFinishComposing(true).get(10, TimeUnit.SECONDS);
        reportValue("After finishing composition in place, input value is ", "one", "\u4f60\u597dxy");
    }

    /**
     * Check 5: Caret position round-trip, required so the OS IME candidate window floats next to the caret.
     *
     * <p>Verifies both that the host reports character bounds falling within the focused DOM input element,
     * and that the converted screen coordinates fall within the panel's screen bounds.
     */
    private static void checkCaretPosition() throws Exception {
        System.out.println("\nCheck 5: Caret position round-trip");
        focusField("one");
        setComposition("weizhi");
        Thread.sleep(300);

        CompositionRange range = panel.compositionRange();
        report("Host reported caret bounds" + (range == null ? "" : " (" + range.characterBounds().size() + " character rects)"),
                range != null && !range.characterBounds().isEmpty());
        if (range == null || range.characterBounds().isEmpty()) {
            return;
        }

        Rectangle caret = range.caretBounds();
        Rectangle field = fieldBounds("one");
        boolean inside = caret.x >= field.x - 4 && caret.x <= field.x + field.width + 4
                && caret.y >= field.y - 4 && caret.y <= field.y + field.height + 4;
        report("Caret " + describe(caret) + " lies within input field " + describe(field), inside);

        Rectangle onScreen = SwingUtilities.isEventDispatchThread()
                ? panel.getTextLocation(null)
                : textLocationOnEdt();
        Point origin = panelOriginOnScreen();
        Rectangle panelOnScreen = new Rectangle(origin.x, origin.y, panel.getWidth(), panel.getHeight());
        report("Screen coordinates " + describe(onScreen) + " lie within panel screen bounds " + describe(panelOnScreen),
                panelOnScreen.contains(onScreen.x, onScreen.y));
    }

    /** Prints the manual IME verification checklist for OS-level IME integration. */
    private static void printManualChecklist() {
        System.out.println("""

                ---- Manual verification checklist (requires interactive OS IME) ----
                Launch a windowed demo (e.g. ImeDemo), switch to the system Pinyin IME, and verify:

                  1. Type 'nihao' into the input field; underlined pre-edit text appears.
                  2. Select a candidate; the committed CJK characters enter the input field.
                  3. The OS candidate window floats near the text caret rather than at a screen/window corner.
                  4. Toggle between CJK and English input modes several times; both work normally.""");
    }

    // ---------------------------------------------------------------- Helpers

    private static void setComposition(String text) throws Exception {
        browser.imeSetComposition(text,
                        List.of(CompositionUnderline.plain(0, text.length(), false)),
                        TextRange.NONE,
                        new TextRange(text.length(), text.length()))
                .get(10, TimeUnit.SECONDS);
    }

    private static Rectangle textLocationOnEdt() throws Exception {
        Rectangle[] holder = new Rectangle[1];
        SwingUtilities.invokeAndWait(() -> holder[0] = panel.getTextLocation(null));
        return holder[0];
    }

    private static Point panelOriginOnScreen() throws Exception {
        Point[] holder = new Point[1];
        SwingUtilities.invokeAndWait(() -> holder[0] = panel.getLocationOnScreen());
        return holder[0];
    }

    /** Returns the input element's bounding rectangle in logical page pixels (matching host caret coordinates). */
    private static Rectangle fieldBounds(String id) throws Exception {
        Object result = browser.executeJavaScript(
                "(function(){var r=document.getElementById('" + id + "').getBoundingClientRect();"
                        + "return Math.round(r.left)+','+Math.round(r.top)+','"
                        + "+Math.round(r.width)+','+Math.round(r.height);})()").get(10, TimeUnit.SECONDS);
        String[] parts = String.valueOf(result).split(",");
        return new Rectangle(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]),
                Integer.parseInt(parts[2]), Integer.parseInt(parts[3]));
    }

    private static String compositionExpression() {
        return "window.composition.map(function(e){return e.type + (e.data ? ':' + e.data : '')})"
                + ".join(',')";
    }

    private static String compositionLog() throws Exception {
        return String.valueOf(browser.executeJavaScript(compositionExpression())
                .get(10, TimeUnit.SECONDS));
    }

    private static void focusField(String id) throws Exception {
        browser.executeJavaScript("document.getElementById('" + id + "').focus(); ''")
                .get(10, TimeUnit.SECONDS);
        Thread.sleep(80);
    }

    private static String value(String id) throws Exception {
        return String.valueOf(browser.executeJavaScript(
                "document.getElementById('" + id + "').value").get(10, TimeUnit.SECONDS));
    }

    /**
     * Waits for an input element to reach the expected value before reading and logging its post-wait value
     * (avoiding Java's left-to-right argument evaluation reading a stale pre-wait value).
     */
    private static void reportValue(String prefix, String id, String expected) throws Exception {
        boolean passed = waitForValue(id, expected);
        report(prefix + quote(value(id)), passed);
    }

    private static boolean waitForValue(String id, String expected) throws Exception {
        return waitFor("document.getElementById('" + id + "').value", expected);
    }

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

    private static String describe(Rectangle rectangle) {
        return rectangle == null ? "(none)"
                : rectangle.x + "," + rectangle.y + " " + rectangle.width + "x" + rectangle.height;
    }

    private static String quote(String text) {
        return "\"" + text + "\"";
    }

    private static void report(String description, boolean passed) {
        System.out.println((passed ? "  [PASS] " : "  [FAIL] ") + description);
        if (!passed) {
            failures.add(description);
        }
    }
}
