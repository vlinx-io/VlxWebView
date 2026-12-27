package io.vlinx.webview.demo;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.ime.CompositionRange;
import io.vlinx.webview.swing.BrowserPanel;

import javax.imageio.ImageIO;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JEditorPane;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Rectangle;
import java.awt.event.InputMethodEvent;
import java.awt.event.InputMethodListener;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Interactive manual test wizard guiding a tester through the four capabilities that require live
 * human/OS interaction (physical keyboard, CJK input method, native file chooser, and external file drag-and-drop)
 * and generating a Markdown test report.
 *
 * <pre>
 * tools/manual-test.sh
 * </pre>
 *
 * <p>Displays the test web page on the left and step-by-step instructions with real-time automated
 * DOM/AWT detection checks on the right. Observable DOM/AWT milestones check off automatically, while
 * visual checks (such as candidate window position and native dialog appearance) are confirmed by clicking
 * Pass or Fail.
 *
 * <p>Passing {@code --smoke} runs an automated self-check verifying page loading, state polling, UI rendering,
 * and native file dialog invocation, then exits automatically.
 */
public final class ManualTestGuide {

    private static final Path WORK_DIR =
            Path.of(System.getProperty("user.home"), "Temp", "vlx-webview-manual-test");

    private static final String OS = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);

    /** Platform-appropriate shortcut modifier key and file manager name shown in instructions. */
    private static final String MOD_KEY = OS.contains("mac") ? "Command" : "Ctrl";
    private static final String FILE_MANAGER =
            OS.contains("mac") ? "Finder" : OS.contains("win") ? "File Explorer" : "the file manager";

    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd_HHmm");
    private static final DateTimeFormatter DOC_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    /** An automated detection check backed by a key in the polled page state. */
    private record Check(String key, String label) {
    }

    /** A manual test item. */
    private record Item(String id, String title, String steps, List<Check> checks, String manualNote) {
        Item {
            title = forPlatform(title);
            steps = forPlatform(steps);
        }
    }

    private static String forPlatform(String text) {
        return text.replace("{MOD}", MOD_KEY).replace("{FILES}", FILE_MANAGER);
    }

    private enum Verdict {
        NOT_RUN("Not Run"), PASS("Pass"), FAIL("Fail"), SKIP("Skip");

        final String text;

        Verdict(String text) {
            this.text = text;
        }
    }

    private static final List<Item> ITEMS = List.of(
            new Item("kb", "1. Physical Keyboard",
                    """
                    <ol>
                    <li>Click the <b>Single-line input</b> on the left page.</li>
                    <li>Type <code>Hello 2026</code>, holding Shift for uppercase H.</li>
                    <li>Press Backspace twice, then press Left Arrow once.</li>
                    <li>Hold Shift and press Left Arrow twice to select text.</li>
                    <li>Press {MOD}+A to select all, then {MOD}+C to copy.</li>
                    <li>Click the <b>Multiline textarea</b> below and press {MOD}+V to paste.</li>
                    <li>Press Tab once inside the multiline textarea.</li>
                    </ol>
                    """,
                    List.of(
                            new Check("k_typed", "Single-line input contains 'Hello 202'"),
                            new Check("k_funckeys", "Backspace and Arrow keys reported matching key and code"),
                            new Check("k_shiftsel", "Shift + Arrow selected text"),
                            new Check("k_paste", "Copy and paste succeeded; both inputs match"),
                            new Check("k_tab", "Tab moved focus to the next button")),
                    "Once all automated checks are ticked, confirm that text editing and focus visuals look normal."),
            new Item("ime", "2. CJK Input Method",
                    """
                    <ol>
                    <li>Click the input field on the left page.</li>
                    <li>Switch to the system Pinyin input method.</li>
                    <li>Type <code>nihao</code> and verify that underlined pre-edit text appears.</li>
                    <li>Check the OS candidate window position: it should float next to the input caret.</li>
                    <li>Select the candidate <code>\u4f60\u597d</code>.</li>
                    <li>Type <code>shijie</code> and press Esc to cancel; no residual pre-edit text should remain.</li>
                    <li>Switch back to English, type a few letters, then switch back to CJK and type again.</li>
                    </ol>
                    """,
                    List.of(
                            new Check("i_awt", "OS input method events delivered to the Swing window"),
                            new Check("i_composing", "Page received pre-edit composition string"),
                            new Check("i_commit", "\"\u4f60\u597d\" committed into the input field"),
                            new Check("i_cancel", "Pre-edit composition canceled after pressing Esc")),
                    "Candidate window placement requires visual confirmation: it must appear near the input caret rather than at a screen or window corner."),
            new Item("file", "3. File Chooser",
                    """
                    <ol>
                    <li>Click <b>Choose a single file</b> on the left page and pick any file in the dialog.</li>
                    <li>Click <b>Choose multiple files</b> and hold {MOD} to select two or more files.</li>
                    <li>Click <b>Choose a single file</b> again and click Cancel in the dialog.</li>
                    </ol>
                    """,
                    List.of(
                            new Check("f_single", "Page received the selected single file"),
                            new Check("f_multi", "Page received multiple selected files"),
                            new Check("f_cancel", "Page received cancel event after dismissing dialog")),
                    "Confirm that the native file chooser matches standard OS dialogs and displays file names and sizes accurately."),
            new Item("drop", "4. Drag Files from {FILES}",
                    """
                    <ol>
                    <li>Open {FILES} and locate any file.</li>
                    <li>Drag and drop it onto the <b>dashed drop zone</b> on the left page.</li>
                    <li>Select two or more files together and drag them into the dashed drop zone.</li>
                    <li>Drag a file onto the <b>Drop onto this file input</b> control and release.</li>
                    </ol>
                    """,
                    List.of(
                            new Check("d_single", "Single dropped file received by page"),
                            new Check("d_multi", "Multiple dropped files all received by page"),
                            new Check("d_input", "Dropping onto file input selected the file")),
                    "Confirm that the mouse cursor and drop-zone highlight update smoothly while dragging."));

    private final boolean smoke;
    private final Browser browser;
    private BrowserPanel panel;
    private JFrame frame;
    private Timer pollTimer;
    private JEditorPane guide;
    private JLabel progress;
    private JTextField note;
    private JButton prev;
    private JButton next;

    private int current = 0;
    private final Map<String, Verdict> verdicts = new LinkedHashMap<>();
    private final Map<String, String> notes = new LinkedHashMap<>();
    private final Map<String, String> state = new LinkedHashMap<>();
    private final AtomicInteger awtImeEvents = new AtomicInteger();
    private final AtomicBoolean polling = new AtomicBoolean();
    private String lastGuideHtml = "";

    private ManualTestGuide(Browser browser, boolean smoke) {
        this.browser = browser;
        this.smoke = smoke;
        for (Item item : ITEMS) {
            verdicts.put(item.id(), Verdict.NOT_RUN);
            notes.put(item.id(), "");
        }
    }

    public static void main(String[] args) throws Exception {
        boolean smoke = List.of(args).contains("--smoke");
        Path host = BrowserOptions.defaultHostExecutable();
        if (host == null || !Files.isExecutable(host)) {
            System.err.println("Host executable not found; specify via -Dvlxwebview.host=<path>");
            System.exit(2);
        }
        Files.createDirectories(WORK_DIR);
        Path page = WORK_DIR.resolve("manual-test.html");
        Files.writeString(page, forPlatform(PAGE), StandardCharsets.UTF_8);

        CompletableFuture<Void> loaded = new CompletableFuture<>();
        Browser browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(host)
                .url(page.toUri().toString())
                .size(900, 680)
                .listener(event -> {
                    if (event instanceof BrowserEvent.LoadFinished) {
                        loaded.complete(null);
                    }
                })
                .build());
        ManualTestGuide app = new ManualTestGuide(browser, smoke);
        CompletableFuture<Void> closed = new CompletableFuture<>();
        try {
            loaded.get(30, TimeUnit.SECONDS);
            SwingUtilities.invokeAndWait(() -> app.open(closed));
            if (smoke) {
                app.runSmoke();
                SwingUtilities.invokeAndWait(() -> app.frame.dispose());
            }
            closed.get();
        } finally {
            try {
                SwingUtilities.invokeAndWait(() -> {
                    if (app.pollTimer != null) {
                        app.pollTimer.stop();
                    }
                    if (app.panel != null) {
                        app.panel.close();
                    }
                    if (app.frame != null) {
                        app.frame.dispose();
                    }
                });
            } finally {
                browser.close();
            }
        }
        System.exit(0);
    }

    // ------------------------------------------------------------------ UI

    private void open(CompletableFuture<Void> closed) {
        panel = new BrowserPanel(browser);
        panel.addInputMethodListener(new InputMethodListener() {
            @Override
            public void inputMethodTextChanged(InputMethodEvent event) {
                awtImeEvents.incrementAndGet();
            }

            @Override
            public void caretPositionChanged(InputMethodEvent event) {
                awtImeEvents.incrementAndGet();
            }
        });

        guide = new JEditorPane("text/html", "");
        guide.setEditable(false);
        guide.setBorder(BorderFactory.createEmptyBorder(8, 12, 8, 12));
        JScrollPane guideScroll = new JScrollPane(guide);
        guideScroll.setBorder(null);

        progress = new JLabel();
        progress.setBorder(BorderFactory.createEmptyBorder(10, 12, 4, 12));

        note = new JTextField();
        note.setToolTipText("Record observations here when an item fails");
        JPanel noteRow = new JPanel(new BorderLayout(6, 0));
        noteRow.setBorder(BorderFactory.createEmptyBorder(4, 12, 4, 12));
        noteRow.add(new JLabel("Notes"), BorderLayout.WEST);
        noteRow.add(note, BorderLayout.CENTER);

        JButton pass = new JButton("Pass");
        JButton fail = new JButton("Fail");
        JButton skip = new JButton("Skip");
        pass.addActionListener(e -> decide(Verdict.PASS));
        fail.addActionListener(e -> decide(Verdict.FAIL));
        skip.addActionListener(e -> decide(Verdict.SKIP));
        JPanel verdictRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4));
        verdictRow.add(pass);
        verdictRow.add(fail);
        verdictRow.add(skip);

        prev = new JButton("Previous");
        next = new JButton("Next");
        JButton finish = new JButton("Finish & Save Report");
        prev.addActionListener(e -> show(current - 1));
        next.addActionListener(e -> show(current + 1));
        finish.addActionListener(e -> finish());
        JPanel navRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4));
        navRow.add(prev);
        navRow.add(next);
        navRow.add(finish);

        JPanel bottom = new JPanel();
        bottom.setLayout(new BoxLayout(bottom, BoxLayout.Y_AXIS));
        bottom.add(noteRow);
        bottom.add(verdictRow);
        bottom.add(navRow);
        bottom.add(Box.createVerticalStrut(6));

        JPanel side = new JPanel(new BorderLayout());
        side.setPreferredSize(new Dimension(430, 680));
        side.add(progress, BorderLayout.NORTH);
        side.add(guideScroll, BorderLayout.CENTER);
        side.add(bottom, BorderLayout.SOUTH);

        frame = new JFrame("VlxWebView Manual Test Guide");
        frame.setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
        frame.add(panel, BorderLayout.CENTER);
        frame.add(side, BorderLayout.EAST);
        frame.pack();
        DemoScreen.place(frame);
        frame.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosed(WindowEvent event) {
                if (pollTimer != null) {
                    pollTimer.stop();
                }
                panel.close();
                closed.complete(null);
            }
        });
        frame.setVisible(true);
        frame.toFront();
        panel.start();

        show(0);
        pollTimer = new Timer(400, e -> poll());
        pollTimer.start();
    }

    private void show(int index) {
        if (index < 0 || index >= ITEMS.size()) {
            return;
        }
        saveNote();
        current = index;
        Item item = ITEMS.get(index);
        note.setText(notes.get(item.id()));
        prev.setEnabled(index > 0);
        next.setEnabled(index < ITEMS.size() - 1);
        browser.executeJavaScript("vlxShow('" + item.id() + "')");
        lastGuideHtml = "";
        render();
        panel.requestFocusInWindow();
    }

    private void decide(Verdict verdict) {
        Item item = ITEMS.get(current);
        saveNote();
        verdicts.put(item.id(), verdict);
        if (verdict == Verdict.FAIL && notes.get(item.id()).isBlank()) {
            String text = JOptionPane.showInputDialog(frame, "Describe what happened (optional):", "Fail",
                    JOptionPane.PLAIN_MESSAGE);
            if (text != null) {
                notes.put(item.id(), text.trim());
                note.setText(text.trim());
            }
        }
        if (current < ITEMS.size() - 1) {
            show(current + 1);
        } else {
            lastGuideHtml = "";
            render();
        }
    }

    private void saveNote() {
        if (note != null && current < ITEMS.size()) {
            notes.put(ITEMS.get(current).id(), note.getText().trim());
        }
    }

    private void render() {
        Item item = ITEMS.get(current);
        progress.setText("<html><b>Item " + (current + 1) + " of " + ITEMS.size() + "</b> &nbsp; "
                + summaryLine() + "</html>");

        StringBuilder html = new StringBuilder();
        html.append("<html><body style='font-family:sans-serif;font-size:13pt'>");
        html.append("<h2>").append(item.title()).append("</h2>");
        html.append("<p><b>Steps</b></p>").append(item.steps());
        html.append("<p><b>Automated Checks</b></p><table cellpadding='2'>");
        for (Check check : item.checks()) {
            boolean ok = passed(check.key());
            html.append("<tr><td style='color:").append(ok ? "#1a7f37" : "#999999").append("'>")
                    .append(ok ? "✔" : "○").append("</td><td>").append(check.label());
            String detail = state.get(check.key() + "_detail");
            if (detail != null && !detail.isBlank()) {
                html.append("<br><span style='color:#666666;font-size:11pt'>")
                        .append(escape(detail)).append("</span>");
            }
            html.append("</td></tr>");
        }
        html.append("</table>");
        if (item.id().equals("kb")) {
            String keys = state.getOrDefault("k_lastkeys", "");
            if (!keys.isBlank()) {
                html.append("<p style='color:#666666;font-size:11pt'>Recent keystrokes (key / code):<br>")
                        .append(escape(keys)).append("</p>");
            }
        }
        if (item.id().equals("ime")) {
            html.append("<p style='color:#666666;font-size:11pt'>").append(caretText()).append("</p>");
        }
        html.append("<p><b>Manual Verification</b></p><p>").append(item.manualNote()).append("</p>");
        html.append("<p>Verdict: <b>").append(verdicts.get(item.id()).text).append("</b></p>");
        html.append("</body></html>");

        String text = html.toString();
        if (!text.equals(lastGuideHtml)) {
            lastGuideHtml = text;
            guide.setText(text);
            guide.setCaretPosition(0);
        }
    }

    private String summaryLine() {
        long done = verdicts.values().stream().filter(v -> v != Verdict.NOT_RUN).count();
        return "Completed " + done + " item(s)";
    }

    private String caretText() {
        CompositionRange range = panel.compositionRange();
        Rectangle caret = range == null ? null : range.caretBounds();
        if (caret == null) {
            return "While composing with an IME, the caret's screen coordinates appear here to verify candidate window placement.";
        }
        Rectangle onScreen = panel.getTextLocation(null);
        return "Caret screen coordinates: (" + onScreen.x + ", " + onScreen.y + "); candidate window should appear nearby.";
    }

    // ------------------------------------------------------------------ Polling

    private void poll() {
        if (!polling.compareAndSet(false, true)) {
            return;
        }
        browser.executeJavaScript("window.vlxState ? vlxState() : ''").whenComplete((value, error) -> {
            polling.set(false);
            if (error != null || value == null) {
                return;
            }
            Map<String, String> fresh = parse(String.valueOf(value));
            fresh.put("i_awt", awtImeEvents.get() > 0 ? "1" : "0");
            fresh.put("i_awt_detail", awtImeEvents.get() > 0 ? "Received " + awtImeEvents.get() + " event(s)" : "");
            SwingUtilities.invokeLater(() -> {
                state.clear();
                state.putAll(fresh);
                render();
            });
        });
    }

    private boolean passed(String key) {
        return "1".equals(state.get(key));
    }

    private static Map<String, String> parse(String text) {
        Map<String, String> map = new LinkedHashMap<>();
        for (String line : text.split("\n")) {
            int eq = line.indexOf('=');
            if (eq > 0) {
                map.put(line.substring(0, eq), line.substring(eq + 1));
            }
        }
        return map;
    }

    // ------------------------------------------------------------------ Report

    private void finish() {
        saveNote();
        LocalDateTime now = LocalDateTime.now();
        Path report = WORK_DIR.resolve("Manual_Test_Report_" + FILE_TIME.format(now) + ".md");
        try {
            Files.writeString(report, buildReport(now), StandardCharsets.UTF_8);
        } catch (IOException e) {
            JOptionPane.showMessageDialog(frame, "Failed to write report: " + e.getMessage());
            return;
        }
        System.out.println("Test report saved: " + report);
        JOptionPane.showMessageDialog(frame, "Test report saved to:\n" + report, "Testing Complete",
                JOptionPane.INFORMATION_MESSAGE);
    }

    private String buildReport(LocalDateTime now) {
        StringBuilder md = new StringBuilder();
        md.append("# VlxWebView Manual Test Report\n\n");
        md.append("* Created: ").append(DOC_TIME.format(now)).append("\n\n");
        md.append("* Updated: ").append(DOC_TIME.format(now)).append("\n\n");
        md.append("* OS: ").append(System.getProperty("os.name")).append(' ')
                .append(System.getProperty("os.version")).append(' ').append(System.getProperty("os.arch"))
                .append("\n\n");
        md.append("* Java: ").append(System.getProperty("java.version")).append("\n\n");
        md.append("***\n\n## Summary\n\n| Item | Verdict | Automated Checks |\n| --- | --- | --- |\n");
        for (Item item : ITEMS) {
            long ok = item.checks().stream().filter(c -> passed(c.key())).count();
            md.append("| ").append(item.title()).append(" | ").append(verdicts.get(item.id()).text)
                    .append(" | ").append(ok).append(" / ").append(item.checks().size()).append(" |\n");
        }
        for (Item item : ITEMS) {
            md.append("\n## ").append(item.title()).append("\n\n");
            md.append("Verdict: ").append(verdicts.get(item.id()).text).append("\n\n");
            for (Check check : item.checks()) {
                md.append("* ").append(passed(check.key()) ? "[x] " : "[ ] ").append(check.label());
                String detail = state.get(check.key() + "_detail");
                if (detail != null && !detail.isBlank()) {
                    md.append(": ").append(detail);
                }
                md.append("\n");
            }
            String n = notes.get(item.id());
            if (!n.isBlank()) {
                md.append("\nNotes: ").append(n).append("\n");
            }
        }
        return md.toString();
    }

    // ------------------------------------------------------------------ Smoke Mode

    /** Smoke mode: cycles through sections, polls page state, checks native file dialog, and saves a screenshot. */
    private void runSmoke() throws Exception {
        List<String> problems = new ArrayList<>();
        for (int i = 0; i < ITEMS.size(); i++) {
            int index = i;
            SwingUtilities.invokeAndWait(() -> show(index));
            Thread.sleep(1500);
            Object shown = browser.executeJavaScript("document.querySelector('section.active').id")
                    .get(5, TimeUnit.SECONDS);
            Object keys = browser.executeJavaScript("vlxState().split('\\n').length").get(5, TimeUnit.SECONDS);
            String id = ITEMS.get(i).id();
            System.out.println("Item " + (i + 1) + " (" + id + "): active section=" + shown + ", state lines=" + keys);
            if (!id.equals(String.valueOf(shown))) {
                problems.add("Section did not switch to " + id);
            }
        }
        // Simulate text input to verify the DOM-state -> periodic-poll -> UI-checkmark pipeline.
        SwingUtilities.invokeAndWait(() -> show(0));
        browser.executeJavaScript("const i = document.getElementById('kbInput');"
                + "i.value = 'Hello 2026'; i.dispatchEvent(new Event('input'));").get(5, TimeUnit.SECONDS);
        Thread.sleep(1500);
        boolean[] ticked = new boolean[1];
        SwingUtilities.invokeAndWait(() -> ticked[0] = passed("k_typed") && lastGuideHtml.contains("✔"));
        System.out.println("Automated check ticked after simulated input: " + (ticked[0] ? "yes" : "no"));
        if (!ticked[0]) {
            problems.add("Automated check did not tick after simulated input");
        }

        // Click the file input, verify a native AWT FileDialog appears, dismiss it, and confirm cancel delivery.
        SwingUtilities.invokeAndWait(() -> show(2));
        Thread.sleep(800);
        String center = String.valueOf(browser.executeJavaScript(
                "(() => { const r = document.getElementById('file1').getBoundingClientRect();"
                        + " return Math.round(r.x + r.width / 2) + ',' + Math.round(r.y + r.height / 2); })()")
                .get(5, TimeUnit.SECONDS));
        int cx = Integer.parseInt(center.split(",")[0]);
        int cy = Integer.parseInt(center.split(",")[1]);
        browser.sendMouseMove(cx, cy, 0);
        browser.sendMousePress(cx, cy, io.vlinx.webview.MouseButton.LEFT, 1, 0);
        browser.sendMouseRelease(cx, cy, io.vlinx.webview.MouseButton.LEFT, 1, 0);
        java.awt.Window dialog = null;
        for (int i = 0; i < 50 && dialog == null; i++) {
            Thread.sleep(100);
            for (java.awt.Window window : java.awt.Window.getWindows()) {
                if (window.isVisible() && window != frame) {
                    dialog = window;
                }
            }
        }
        if (dialog == null) {
            problems.add("No file dialog appeared after clicking file input");
        } else {
            boolean system = dialog instanceof java.awt.FileDialog;
            System.out.println("Opened dialog: " + dialog.getClass().getName() + (system ? " (native FileDialog)" : " (non-native dialog)"));
            if (!system) {
                problems.add("Expected native FileDialog, got: " + dialog.getClass().getName());
            }
            Thread.sleep(1000);
            java.awt.Window toClose = dialog;
            SwingUtilities.invokeLater(() -> toClose.setVisible(false));
            Thread.sleep(1500);
            boolean[] cancelled = new boolean[1];
            SwingUtilities.invokeAndWait(() -> cancelled[0] = passed("f_cancel"));
            System.out.println("Page received cancel after closing dialog: " + (cancelled[0] ? "yes" : "no"));
            if (!cancelled[0]) {
                problems.add("Page did not receive cancel event after closing dialog");
            }
        }

        Path shot = WORK_DIR.resolve("smoke.png");
        SwingUtilities.invokeAndWait(() -> {
            try {
                ImageIO.write(panel.snapshot(), "png", shot.toFile());
            } catch (IOException e) {
                problems.add("Snapshot failed: " + e.getMessage());
            }
        });
        System.out.println("Page snapshot: " + shot);
        System.out.println(problems.isEmpty() ? "Smoke check passed" : "Smoke check failed: " + problems);
        if (!problems.isEmpty()) {
            System.exit(1);
        }
    }

    private static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\\n", "<br>");
    }

    // ------------------------------------------------------------------ Test Page

    private static final String PAGE = """
            <!doctype html>
            <html lang="en">
            <head>
            <meta charset="utf-8">
            <title>VlxWebView Manual Test</title>
            <style>
              body { font: 16px -apple-system, BlinkMacSystemFont, "Segoe UI", "PingFang SC", "Microsoft YaHei", sans-serif; margin: 24px; color: #222; }
              section { display: none; }
              section.active { display: block; }
              h1 { font-size: 22px; margin: 0 0 16px; }
              label { display: block; margin: 14px 0 6px; color: #555; }
              input[type=text], textarea { font-size: 18px; width: 520px; padding: 6px 8px; }
              textarea { height: 90px; }
              button { font-size: 16px; padding: 8px 16px; margin: 12px 8px 0 0; }
              .drop { width: 520px; height: 160px; border: 3px dashed #999; border-radius: 10px;
                      display: flex; align-items: center; justify-content: center; color: #777; }
              .drop.over { border-color: #1a73e8; background: #eef4ff; color: #1a73e8; }
              .out { margin-top: 10px; color: #1a7f37; white-space: pre-wrap; font-size: 14px; }
            </style>
            </head>
            <body>

            <section id="kb">
              <h1>1. Physical Keyboard</h1>
              <label>Single-line input</label>
              <input type="text" id="kbInput" autocomplete="off">
              <label>Multiline textarea</label>
              <textarea id="kbArea"></textarea>
              <div><button id="kbTabTarget">Tab focus should land here</button></div>
            </section>

            <section id="ime">
              <h1>2. CJK Input Method</h1>
              <label>Input field</label>
              <input type="text" id="imeInput" autocomplete="off">
            </section>

            <section id="file">
              <h1>3. File Chooser</h1>
              <label for="file1">Choose a single file</label>
              <input type="file" id="file1">
              <label for="file2">Choose multiple files</label>
              <input type="file" id="file2" multiple>
              <div class="out" id="fileOut"></div>
            </section>

            <section id="drop">
              <h1>4. Drag Files from {FILES}</h1>
              <div class="drop" id="dropZone">Drop files here</div>
              <label for="file3">Drop onto this file input</label>
              <input type="file" id="file3" multiple>
              <div class="out" id="dropOut"></div>
            </section>

            <script>
            const S = {};
            const keyLog = [];
            let lastKey = '';
            const $ = id => document.getElementById(id);
            const describeFiles = files => Array.from(files).map(f => f.name + ' (' + f.size + ' bytes)').join(', ');

            window.vlxShow = id => {
              document.querySelectorAll('section').forEach(s => s.classList.toggle('active', s.id === id));
            };
            vlxShow('kb');

            // 1. Keyboard
            document.addEventListener('keydown', e => {
              lastKey = e.key;
              keyLog.push(e.key + ' / ' + e.code);
              if (keyLog.length > 6) keyLog.shift();
              const funcs = ['Backspace', 'ArrowLeft', 'ArrowRight', 'ArrowUp', 'ArrowDown'];
              if (funcs.includes(e.key) && e.code === e.key) S['seen_' + e.key] = true;
              if (S.seen_Backspace && S.seen_ArrowLeft) S.k_funckeys = true;
            }, true);
            document.addEventListener('keyup', e => {
              const el = document.activeElement;
              if (e.shiftKey && el && el.id === 'kbInput' && el.selectionEnd - el.selectionStart > 0) {
                S.k_shiftsel = true;
                S.k_shiftsel_detail = 'Selected "' + el.value.substring(el.selectionStart, el.selectionEnd) + '"';
              }
            }, true);
            $('kbInput').addEventListener('input', () => {
              if ($('kbInput').value.includes('Hello 202')) S.k_typed = true;
            });
            $('kbArea').addEventListener('input', () => {
              const a = $('kbArea').value, b = $('kbInput').value;
              if (a.length > 0 && a === b) { S.k_paste = true; S.k_paste_detail = 'Pasted "' + a + '"'; }
            });
            $('kbTabTarget').addEventListener('focus', () => { if (lastKey === 'Tab') S.k_tab = true; });

            // 2. Input Method
            $('imeInput').addEventListener('compositionupdate', e => {
              if (e.data && /[a-z]/i.test(e.data)) { S.i_composing = true; S.i_composing_detail = 'Pre-edit "' + e.data + '"'; }
            });
            $('imeInput').addEventListener('compositionend', e => {
              if (!e.data) S.i_cancel = true;
            });
            $('imeInput').addEventListener('input', () => {
              if ($('imeInput').value.includes('\u4f60\u597d')) { S.i_commit = true; S.i_commit_detail = 'Input value "' + $('imeInput').value + '"'; }
            });

            // 3. File Chooser
            $('file1').addEventListener('change', e => {
              if (e.target.files.length === 1) { S.f_single = true; S.f_single_detail = describeFiles(e.target.files); }
              $('fileOut').textContent = 'Single: ' + describeFiles(e.target.files);
            });
            $('file1').addEventListener('cancel', () => { S.f_cancel = true; });
            $('file2').addEventListener('change', e => {
              if (e.target.files.length >= 2) { S.f_multi = true; S.f_multi_detail = describeFiles(e.target.files); }
              $('fileOut').textContent = 'Multiple: ' + describeFiles(e.target.files);
            });

            // 4. Drag and Drop
            const zone = $('dropZone');
            ['dragenter', 'dragover'].forEach(t => zone.addEventListener(t, e => { e.preventDefault(); zone.classList.add('over'); }));
            zone.addEventListener('dragleave', () => zone.classList.remove('over'));
            zone.addEventListener('drop', e => {
              e.preventDefault();
              zone.classList.remove('over');
              const files = e.dataTransfer.files;
              if (files.length === 1) { S.d_single = true; S.d_single_detail = describeFiles(files); }
              if (files.length >= 2) { S.d_multi = true; S.d_multi_detail = describeFiles(files); }
              $('dropOut').textContent = 'Received: ' + describeFiles(files);
            });
            $('file3').addEventListener('change', e => {
              if (e.target.files.length >= 1) { S.d_input = true; S.d_input_detail = describeFiles(e.target.files); }
            });

            window.vlxState = () => {
              const lines = [];
              for (const [k, v] of Object.entries(S)) {
                if (k.startsWith('seen_')) continue;
                lines.push(k + '=' + (v === true ? '1' : String(v).replace(/\\n/g, ' ')));
              }
              lines.push('k_lastkeys=' + keyLog.join('\\\\n'));
              return lines.join('\\n');
            };
            </script>
            </body>
            </html>
            """;
}
