package io.vlinx.webview.demo;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.ime.CompositionRange;
import io.vlinx.webview.swing.BrowserPanel;

import javax.swing.JFrame;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Desktop;
import java.awt.KeyboardFocusManager;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.InputMethodEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.font.TextAttribute;
import java.awt.font.TextHitInfo;
import java.awt.im.InputMethodHighlight;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.AttributedString;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/**
 * Integration regression suite verifying public AWT {@link InputMethodEvent} forwarding through
 * {@link BrowserPanel} into a live rendered page.
 *
 * <p>Dispatches synthetic AWT input-method events; does not substitute for OS-level IME, native
 * candidate window, or physical keyboard testing.
 */
public final class SwingImeEventAcceptance {
    private static final List<String> failures = new ArrayList<>();
    private static int checks;
    private static Browser browser;
    private static BrowserPanel panel;
    private static JFrame window;
    private static JPanel launchAnchor;

    private SwingImeEventAcceptance() { }

    public static void main(String[] args) throws Exception {
        try {
            Path directory = Path.of(System.getProperty("user.home"), "swing-ime-event-acceptance");
            Files.createDirectories(directory);
            Path page = directory.resolve("page.html");
            Files.writeString(page, """
                    <!doctype html><meta charset="utf-8">
                    <style>body{margin:20px}input,textarea{display:block;width:360px;
                    margin:16px 0;font:22px sans-serif}input{height:42px}textarea{height:100px}</style>
                    <input id="one"><textarea id="multi"></textarea><input id="password" type="password">
                    <script>window.imeEvents=[];
                    for(const type of ['compositionstart','compositionupdate','compositionend'])
                    document.addEventListener(type,e=>imeEvents.push(e.target.id+':'+type));</script>
                    """);
            // Establish genuine Java window focus before starting the separate host process.
            onEdt(() -> {
                launchAnchor = new JPanel();
                launchAnchor.setFocusable(true);
                launchAnchor.setPreferredSize(new Dimension(600, 440));
                window = new JFrame("VlxWebView Swing IME Event Integration");
                window.setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
                window.addWindowFocusListener(new WindowAdapter() {
                    @Override
                    public void windowGainedFocus(WindowEvent event) {
                        Component target = panel == null ? launchAnchor : panel;
                        boolean accepted = target.requestFocusInWindow();
                        logFocus("windowGainedFocus requestAccepted=" + accepted);
                    }

                    @Override
                    public void windowLostFocus(WindowEvent event) {
                        logFocus("windowLostFocus");
                    }
                });
                window.setContentPane(launchAnchor);
                window.pack();
                DemoScreen.place(window);
                window.setVisible(true);
                window.toFront();
                window.requestFocus();
                launchAnchor.requestFocusInWindow();
                logFocus("showReturned-beforeBrowser");
                return null;
            });
            boolean beforeBrowserFocused = await(() -> onEdt(() ->
                    window.isActive() && window.isFocused() && launchAnchor.isFocusOwner()));
            onEdt(() -> { logFocus("beforeBrowserFocused=" + beforeBrowserFocused); return null; });
            if (!beforeBrowserFocused) {
                throw new IllegalStateException("Java window focus was not ready before launching Browser");
            }
            CompletableFuture<Void> loaded = new CompletableFuture<>();
            browser = Browser.launch(BrowserOptions.builder()
                    .hostExecutable(BrowserOptions.defaultHostExecutable())
                    .url(page.toUri().toString()).size(600, 440).deviceScaleFactor(1)
                    .listener(event -> {
                        if (event instanceof BrowserEvent.LoadFinished) loaded.complete(null);
                    }).build());
            loaded.get(20, TimeUnit.SECONDS);
            onEdt(() -> {
                logFocus("afterBrowserLoad-beforePanelReplacement");
                panel = new BrowserPanel(browser);
                window.setContentPane(panel);
                window.pack();
                window.toFront();
                panel.start();
                panel.requestFocusInWindow();
                logFocus("afterPanelReplacement");
                return null;
            });
            panel.defaultHandlersReady().get(5, TimeUnit.SECONDS);
            onEdt(() -> {
                boolean foregroundSupported = Desktop.isDesktopSupported()
                        && Desktop.getDesktop().isSupported(Desktop.Action.APP_REQUEST_FOREGROUND);
                if (foregroundSupported) Desktop.getDesktop().requestForeground(false);
                System.out.println("FOREGROUND supported=" + foregroundSupported);
                window.toFront();
                window.requestFocus();
                boolean accepted = panel.requestFocusInWindow();
                logFocus("handlersReady requestAccepted=" + accepted);
                return null;
            });
            boolean focused = await(() -> onEdt(() ->
                    window.isFocused() && panel.isShowing() && panel.isFocusOwner()));
            onEdt(() -> { logFocus("preconditionResult=" + focused); return null; });
            check("Live BrowserPanel is showing and owns AWT focus", focused);
            if (!focused) throw new IllegalStateException("Panel focus required for IME event integration was not ready");
            check("Public InputMethodRequests and InputMethodListeners are registered", onEdt(() ->
                    panel.getInputMethodRequests() != null && panel.getInputMethodListeners().length > 0));
            browser.setFocus(true).get(5, TimeUnit.SECONDS);
            focus("one");
            send("nihao", 0, 5);
            checkValue("AWT Chinese preedit enters live page", "one", "nihao");
            check("Preedit triggers compositionstart on live page", await(() ->
                    Boolean.TRUE.equals(script("imeEvents.includes('one:compositionstart')"))));
            boolean hasRange = await(() -> {
                CompositionRange range = panel.compositionRange();
                return range != null && !range.characterBounds().isEmpty();
            });
            Rectangle field = bounds("one");
            Rectangle caret = hasRange ? panel.compositionRange().caretBounds() : null;
            check("Host composition caret bounds fall within focused input field", caret != null
                    && caret.x >= field.x - 4 && caret.x <= field.x + field.width + 4
                    && caret.y >= field.y - 4 && caret.y <= field.y + field.height + 4);
            check("Public candidate text location maps inside panel screen bounds", hasRange && onEdt(() -> {
                Rectangle location = panel.getInputMethodRequests().getTextLocation(TextHitInfo.leading(5));
                Point origin = panel.getLocationOnScreen();
                return new Rectangle(origin.x, origin.y, panel.getWidth(), panel.getHeight())
                        .contains(location.x, location.y);
            }));
            send("\u4f60\u597d", 2, 0);
            checkValue("AWT Chinese commit replaces preedit", "one", "\u4f60\u597d");
            check("AWT commit triggers compositionend on live page", await(() ->
                    Boolean.TRUE.equals(script("imeEvents.includes('one:compositionend')"))));
            send("\u65e5\u304b\u306a", 1, 2);
            checkValue("Single AWT event commits prefix and sets remaining preedit", "one",
                    "\u4f60\u597d\u65e5\u304b\u306a");
            send("\u672c", 1, 0);
            checkValue("Japanese conversion commit replaces remaining preedit", "one",
                    "\u4f60\u597d\u65e5\u672c");
            send("cancel", 0, 6);
            checkValue("Preedit before cancellation enters page", "one", "\u4f60\u597d\u65e5\u672ccancel");
            send(null, 0, 0);
            checkValue("AWT null text cancels preedit and preserves committed text", "one",
                    "\u4f60\u597d\u65e5\u672c");
            focus("multi");
            send("\u314e", 0, 1);
            send("\ud55c\uae00", 2, 0);
            checkValue("AWT Korean conversion commit enters textarea", "multi", "\ud55c\uae00");
            focus("password");
            send("\u5408\u6210\u6837\u672c", 4, 0);
            checkValue("AWT composition commit enters password input", "password", "\u5408\u6210\u6837\u672c");
            focus("one");
            send("\ud83d\ude80", 2, 0);
            checkValue("AWT UTF-16 surrogate pair commit is preserved intact", "one",
                    "\u4f60\u597d\u65e5\u672c\ud83d\ude80");
            String beforeClose = value("one");
            InputMethodEvent late = onEdt(() -> {
                panel.close();
                InputMethodEvent event = event("\u8fdf\u5230", 2, 0);
                panel.dispatchEvent(event);
                return event;
            });
            check("InputMethodEvent after panel close is consumed without modifying page",
                    await(() -> beforeClose.equals(value("one"))) && late.isConsumed());
            check("Closing BrowserPanel leaves caller-owned Browser alive", browser.isAlive());
        } catch (Throwable error) {
            error.printStackTrace();
            failures.add("Integration regression exception: " + error);
        } finally {
            try {
                onEdt(() -> {
                    if (panel != null) panel.close();
                    if (window != null) window.dispose();
                    return null;
                });
            } catch (Throwable error) {
                error.printStackTrace();
                failures.add("Swing cleanup failed: " + error);
            }
            if (browser != null) {
                try { browser.close(); }
                catch (Throwable error) { error.printStackTrace(); failures.add("Browser cleanup failed: " + error); }
            }
        }
        System.out.println("CHECKS=" + checks + " FAILURES=" + failures.size());
        failures.forEach(failure -> System.err.println("[FAIL] " + failure));
        System.exit(failures.isEmpty() ? 0 : 1);
    }

    private static void focus(String id) throws Exception {
        script("document.getElementById('" + id + "').focus(); ''");
        if (!await(() -> id.equals(String.valueOf(script("document.activeElement.id"))))) {
            throw new IllegalStateException("Page input element did not gain focus: " + id);
        }
    }

    /** Logs actual AWT focus state rather than treating a focus-request return value as granted focus. */
    private static void logFocus(String origin) {
        Component target = panel == null ? launchAnchor : panel;
        var manager = KeyboardFocusManager.getCurrentKeyboardFocusManager();
        System.out.println("FOCUS " + origin + " windowShowing=" + window.isShowing()
                + " windowFocused=" + window.isFocused() + " windowActive=" + window.isActive()
                + " panelShowing=" + target.isShowing() + " panelFocusOwner=" + target.isFocusOwner()
                + " actualOwner=" + (window.getFocusOwner() == null ? "null"
                : window.getFocusOwner().getClass().getName())
                + " managerOwner=" + (manager.getFocusOwner() == null ? "null"
                : manager.getFocusOwner().getClass().getName())
                + " managerActiveIsWindow=" + (manager.getActiveWindow() == window)
                + " managerFocusedIsWindow=" + (manager.getFocusedWindow() == window));
    }

    private static void send(String text, int committed, int caret) throws Exception {
        onEdt(() -> { panel.dispatchEvent(event(text, committed, caret)); return null; });
    }

    private static InputMethodEvent event(String text, int committed, int caret) {
        AttributedString value = text == null ? null : new AttributedString(text);
        if (value != null && committed < text.length()) {
            value.addAttribute(TextAttribute.INPUT_METHOD_HIGHLIGHT,
                    InputMethodHighlight.SELECTED_RAW_TEXT_HIGHLIGHT, committed, text.length());
        }
        return new InputMethodEvent(panel, InputMethodEvent.INPUT_METHOD_TEXT_CHANGED,
                System.currentTimeMillis(), value == null ? null : value.getIterator(), committed,
                text == null || committed == text.length() ? null : TextHitInfo.leading(caret), null);
    }

    private static Object script(String expression) throws Exception {
        return browser.executeJavaScript(expression).get(3, TimeUnit.SECONDS);
    }

    private static String value(String id) throws Exception {
        return String.valueOf(script("document.getElementById('" + id + "').value"));
    }

    private static Rectangle bounds(String id) throws Exception {
        String serialized = String.valueOf(script("(()=>{const r=document.getElementById('" + id
                + "').getBoundingClientRect();return [r.x,r.y,r.width,r.height].map(Math.round).join(',')})()"));
        String[] parts = serialized.split(",");
        return new Rectangle(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]),
                Integer.parseInt(parts[2]), Integer.parseInt(parts[3]));
    }

    private static void checkValue(String description, String id, String expected) throws Exception {
        check(description, await(() -> expected.equals(value(id))));
    }

    private static boolean await(Callable<Boolean> condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        do {
            if (condition.call()) return true;
            Thread.sleep(25);
        } while (System.nanoTime() < deadline);
        return false;
    }

    private static <T> T onEdt(Callable<T> action) throws Exception {
        if (SwingUtilities.isEventDispatchThread()) return action.call();
        FutureTask<T> task = new FutureTask<>(action);
        SwingUtilities.invokeLater(task);
        return task.get(5, TimeUnit.SECONDS);
    }

    private static void check(String description, boolean passed) {
        checks++;
        System.out.println((passed ? "[PASS] " : "[FAIL] ") + description);
        if (!passed) failures.add(description);
    }
}
