package io.vlinx.webview.demo;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.ime.CompositionRange;
import io.vlinx.webview.swing.BrowserPanel;

import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.Rectangle;
import java.awt.event.InputMethodEvent;
import java.awt.event.InputMethodListener;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.nio.file.Path;
import java.text.AttributedCharacterIterator;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Interactive manual IME verification demo: opens a Swing window for typing with a real OS CJK
 * input method while printing AWT input method events and caret coordinates to the terminal.
 *
 * <pre>
 * java -cp target/classes -Dvlxwebview.host=&lt;path-to-vlxhost&gt; \
 *      io.vlinx.webview.demo.ImeDemo
 * </pre>
 *
 * <p>Records live OS input method behavior across both the forward path (OS IME delivering
 * {@link java.awt.event.InputMethodEvent} to Swing and {@link BrowserPanel} forwarding to core)
 * and the reverse path (host reporting caret bounds and {@link BrowserPanel} converting them to screen coordinates).
 *
 * <p>Unlike {@link ImeAcceptance}, which exercises core IME methods directly, this interactive tool
 * verifies live OS pre-edit composition, candidate commit, cancellation, and candidate window placement.
 */
public final class ImeDemo {

    private static final Path WORK_DIR =
            Path.of(System.getProperty("user.home"), "Temp", "vlx-webview-ime-demo");

    public static void main(String[] args) throws Exception {
        Path host = BrowserOptions.defaultHostExecutable();
        if (host == null) {
            System.err.println("Host executable not found; specify via -Dvlxwebview.host=<path>");
            System.exit(2);
        }
        Path page = KeyPage.write(WORK_DIR);
        DemoScreen.printScreens();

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

        CompletableFuture<Void> closed = new CompletableFuture<>();
        BrowserPanel[] holder = new BrowserPanel[1];
        Timer[] caretTimer = new Timer[1];
        JFrame[] frames = new JFrame[1];
        try {
            loaded.get(30, TimeUnit.SECONDS);
            SwingUtilities.invokeAndWait(() -> {
                BrowserPanel panel = new BrowserPanel(browser);
                holder[0] = panel;
                // Attach an auxiliary listener for logging alongside BrowserPanel's built-in listener.
                panel.addInputMethodListener(new InputMethodListener() {
                    @Override
                    public void inputMethodTextChanged(InputMethodEvent event) {
                        System.out.println("[AWT IME] Text changed: " + describe(event));
                    }

                    @Override
                    public void caretPositionChanged(InputMethodEvent event) {
                        System.out.println("[AWT IME] Caret position changed");
                    }
                });

                JFrame frame = new JFrame("VlxWebView Manual IME Verification");
                frames[0] = frame;
                frame.setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
                frame.add(panel);
                frame.pack();
                DemoScreen.place(frame);
                frame.addWindowListener(new WindowAdapter() {
                    @Override
                    public void windowClosed(WindowEvent event) {
                        closed.complete(null);
                    }
                });
                frame.setVisible(true);
                frame.toFront();
                panel.start();
                panel.requestFocusInWindow();

                // Log caret updates so candidate window placement can be compared against screen coordinates.
                caretTimer[0] = new Timer(500, ignored -> printCaret(panel));
                caretTimer[0].start();
            });

            System.out.println("""

                    Window placed on secondary display if available. Please complete these five checks:

                      1. Click the single-line input field in the page and switch to the system Pinyin IME.
                      2. Type 'nihao' -- underlined pre-edit text should appear inside the input field.
                      3. Commit a candidate -- the committed characters should enter the input field.
                      4. Check candidate window placement -- it should float next to the caret, not at a corner.
                      5. Press Esc during composition to verify no residual text remains; toggle CJK/English modes.

                    The terminal logs two categories of diagnostic output:
                      [AWT IME]       OS input method events delivered to the Swing layer
                      [Caret Bounds]  In-page caret rectangle reported by host and converted screen coordinates

                    If no [AWT IME] lines appear while typing with an IME active, AWT did not deliver IME
                    events to the Swing component. Close the window to exit.
                    """);

            closed.get();
        } finally {
            try {
                SwingUtilities.invokeAndWait(() -> {
                    try { if (caretTimer[0] != null) caretTimer[0].stop(); }
                    finally {
                        try { if (holder[0] != null) holder[0].close(); }
                        finally { if (frames[0] != null) frames[0].dispose(); }
                    }
                });
            } finally {
                browser.close();
            }
        }
    }

    private static Rectangle lastCaret;

    private static void printCaret(BrowserPanel panel) {
        CompositionRange range = panel.compositionRange();
        Rectangle caret = range == null ? null : range.caretBounds();
        if (caret == null || caret.equals(lastCaret)) {
            return;
        }
        lastCaret = caret;
        Rectangle onScreen = panel.getTextLocation(null);
        System.out.println("[Caret Bounds] In page: " + caret.x + "," + caret.y
                + " height " + caret.height + "; on screen: " + onScreen.x + "," + onScreen.y
                + " -- candidate window should appear near these screen coordinates");
    }

    private static String describe(InputMethodEvent event) {
        AttributedCharacterIterator text = event.getText();
        if (text == null) {
            return "empty text (IME cleared pre-edit composition)";
        }
        StringBuilder all = new StringBuilder();
        for (char c = text.first(); c != AttributedCharacterIterator.DONE; c = text.next()) {
            all.append(c);
        }
        int committed = event.getCommittedCharacterCount();
        return "full text \"" + all + "\", first " + committed + " char(s) committed, remainder pre-edit";
    }
}
