package io.vlinx.webview.integration;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.frame.EditorCommand;
import io.vlinx.webview.frame.Frame;
import io.vlinx.webview.ui.AbsoluteFontSize;
import io.vlinx.webview.ui.Color;
import io.vlinx.webview.ui.FontName;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Every EditorCommand factory executed on a real page, checking the effect: caret/selection in a
 * textarea, markup in a contenteditable, scroll position of the document. cut/copy/paste use the system
 * clipboard: skipped on macOS unless -Dvlxb.clipboard=true, otherwise its text is saved and restored around them.
 */
public final class EditorCommandAcceptance {
    private static int checks;
    private static Frame frame;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static Object js(String code) throws Exception {
        return frame.executeJavaScriptAsync(code).get(15, TimeUnit.SECONDS);
    }

    private static boolean truthy(String code) throws Exception {
        return Boolean.TRUE.equals(js(code));
    }

    private static void run(EditorCommand command) throws Exception {
        check(command + " executes", Boolean.TRUE.equals(frame.executeAsync(command).get(10, TimeUnit.SECONDS))
                || command.name().route() == EditorCommand.Name.Route.EXEC_COMMAND);
        Thread.sleep(150);
    }

    /** Textarea with value and selection [start, end); returns after focusing it. */
    private static void ta(String value, int start, int end) throws Exception {
        js("var t = document.getElementById('ta'); t.value = " + io.vlinx.webview.Json.stringify(value)
                + "; t.focus(); t.setSelectionRange(" + start + ", " + end + "); 1");
    }

    private static String taValue() throws Exception {
        return String.valueOf(js("document.getElementById('ta').value"));
    }

    private static int[] taSel() throws Exception {
        return new int[] {((Number) js("document.getElementById('ta').selectionStart")).intValue(),
                ((Number) js("document.getElementById('ta').selectionEnd")).intValue()};
    }

    private static String taSelected() throws Exception {
        return String.valueOf(js("var t = document.getElementById('ta'); t.value.substring(t.selectionStart, t.selectionEnd)"));
    }

    /** contenteditable with html, selecting the contents of the element with id sel (or all). */
    private static void ed(String html, String selectId) throws Exception {
        js("var e = document.getElementById('ed'); e.innerHTML = " + io.vlinx.webview.Json.stringify(html)
                + "; e.focus(); var r = document.createRange(); r.selectNodeContents("
                + (selectId == null ? "e" : "document.getElementById('" + selectId + "')")
                + "); var s = getSelection(); s.removeAllRanges(); s.addRange(r); 1");
    }

    private static void edCaretAtEnd(String html) throws Exception {
        js("var e = document.getElementById('ed'); e.innerHTML = " + io.vlinx.webview.Json.stringify(html)
                + "; e.focus(); var r = document.createRange(); r.selectNodeContents(e); r.collapse(false);"
                + " var s = getSelection(); s.removeAllRanges(); s.addRange(r); 1");
    }

    private static String edHtml() throws Exception {
        return String.valueOf(js("document.getElementById('ed').innerHTML"));
    }

    private static void textCommands() throws Exception {
        String text = "hello world foo\nsecond line here";
        ta(text, 5, 5); run(EditorCommand.deleteBackward());
        check("deleteBackward removes the character before the caret", taValue().startsWith("hell world"));
        ta(text, 0, 0); run(EditorCommand.deleteForward());
        check("deleteForward removes the character after the caret", taValue().startsWith("ello world"));
        ta(text, 11, 11); run(EditorCommand.deleteToBeginningOfLine());
        check("deleteToBeginningOfLine", taValue().startsWith(" foo\nsecond"));
        ta(text, 11, 11); run(EditorCommand.deleteWordBackward());
        check("deleteWordBackward", !taValue().contains("world") && taValue().startsWith("hello "));
        ta(text, 6, 6); run(EditorCommand.deleteWordForward());
        check("deleteWordForward", !taValue().contains("world") && taValue().startsWith("hello "));
        ta(text, 11, 11); run(EditorCommand.moveWordLeft());
        check("moveWordLeft", taSel()[0] == 6 && taSel()[1] == 6);
        // Windows moves to the start of the next word (past the space); macOS and Linux stop at the end of this one
        boolean windows = System.getProperty("os.name").startsWith("Windows");
        ta(text, 0, 0); run(EditorCommand.moveWordRight());
        System.out.println("OBSERVED moveWordRight from 0 -> " + taSel()[0] + "," + taSel()[1]);
        int wordEnd = windows ? 6 : 5;
        check("moveWordRight", taSel()[0] == wordEnd && taSel()[1] == wordEnd);
        ta(text, 11, 11); run(EditorCommand.moveWordLeftAndModifySelection());
        check("moveWordLeftAndModifySelection", "world".equals(taSelected()));
        ta(text, 0, 0); run(EditorCommand.moveWordRightAndModifySelection());
        System.out.println("OBSERVED moveWordRightAndModifySelection '" + taSelected() + "'");
        check("moveWordRightAndModifySelection", (windows ? "hello " : "hello").equals(taSelected()));
        ta(text, 20, 20); run(EditorCommand.moveToBeginningOfLine());
        check("moveToBeginningOfLine", taSel()[0] == 16 && taSel()[1] == 16);
        ta(text, 20, 20); run(EditorCommand.moveToBeginningOfLineAndModifySelection());
        check("moveToBeginningOfLineAndModifySelection", "seco".equals(taSelected()));
        ta(text, 0, 0); run(EditorCommand.moveToEndOfLine());
        check("moveToEndOfLine", taSel()[0] == 15 && taSel()[1] == 15);
        ta(text, 0, 0); run(EditorCommand.moveToEndOfLineAndModifySelection());
        check("moveToEndOfLineAndModifySelection", "hello world foo".equals(taSelected()));
        StringBuilder many = new StringBuilder();
        for (int i = 0; i < 200; i++) many.append("line ").append(i).append('\n');
        ta(many.toString(), many.length(), many.length()); run(EditorCommand.movePageUp());
        check("movePageUp moves the caret up", taSel()[0] < many.length() - 30);
        ta(many.toString(), 0, 0);
        js("document.getElementById('ta').scrollTop = 0; 1");
        run(EditorCommand.movePageDown());
        System.out.println("OBSERVED caret after movePageDown: " + taSel()[0]);
        check("movePageDown moves the caret down about a page", taSel()[0] >= 14);
        ta(text, 20, 20); run(EditorCommand.selectLine());
        check("selectLine", taSelected().contains("second line here") && !taSelected().contains("hello"));
        ta("para one\n\npara two here", 14, 14); run(EditorCommand.selectParagraph());
        check("selectParagraph", taSelected().contains("para two here") && !taSelected().contains("one"));
        ta("First one. Second two. Third.", 13, 13); run(EditorCommand.selectSentence());
        check("selectSentence", taSelected().trim().equals("Second two."));
        ta(text, 7, 7); run(EditorCommand.selectWord());
        check("selectWord", "world".equals(taSelected()));
    }

    private static void scrollCommands() throws Exception {
        js("document.activeElement && document.activeElement.blur(); getSelection().removeAllRanges(); window.scrollTo(0, 0); 1");
        run(EditorCommand.scrollToEndOfDocument());
        Thread.sleep(400);
        double max = ((Number) js("document.documentElement.scrollHeight - innerHeight")).doubleValue();
        check("scrollToEndOfDocument", ((Number) js("scrollY")).doubleValue() >= max - 2);
        run(EditorCommand.scrollToBeginningOfDocument());
        Thread.sleep(400);
        check("scrollToBeginningOfDocument", ((Number) js("scrollY")).doubleValue() < 2);
        run(EditorCommand.scrollPageForward());
        Thread.sleep(400);
        double afterPage = ((Number) js("scrollY")).doubleValue();
        check("scrollPageForward scrolls about a page", afterPage > 100);
        run(EditorCommand.scrollPageBackward());
        Thread.sleep(400);
        check("scrollPageBackward scrolls back", ((Number) js("scrollY")).doubleValue() < afterPage);
        run(EditorCommand.scrollLineDown());
        Thread.sleep(400);
        double afterLine = ((Number) js("scrollY")).doubleValue();
        check("scrollLineDown scrolls a little", afterLine > 0 && afterLine < afterPage);
        run(EditorCommand.scrollLineUp());
        Thread.sleep(400);
        check("scrollLineUp scrolls back", ((Number) js("scrollY")).doubleValue() < afterLine);
    }

    private static void formatCommands() throws Exception {
        Object[][] wrap = {
                {EditorCommand.bold(), "<b>"}, {EditorCommand.toggleBold(), "<b>"},
                {EditorCommand.italic(), "<i>"}, {EditorCommand.toggleItalic(), "<i>"},
                {EditorCommand.underline(), "<u>"}, {EditorCommand.toggleUnderline(), "<u>"},
                {EditorCommand.strikethrough(), "<strike>"}, {EditorCommand.superscript(), "<sup>"},
                {EditorCommand.subscript(), "<sub>"},
                {EditorCommand.fontSize(AbsoluteFontSize.xLarge()), "size=\"6\""},
                {EditorCommand.fontName(FontName.of("Courier New")), "Courier New"},
                {EditorCommand.foregroundColor(Color.rgb(1, 0, 0)), "color"},
                {EditorCommand.foregroundColor("blue"), "color"},
                {EditorCommand.backgroundColor(Color.rgb(0, 1, 0)), "background-color"},
                {EditorCommand.backgroundColor("yellow"), "background-color"},
                {EditorCommand.createLink("https://example.test/"), "href=\"https://example.test/\""},
        };
        for (Object[] c : wrap) {
            ed("<p><span id=\"w\">word</span> rest</p>", "w");
            run((EditorCommand) c[0]);
            check(c[0] + " wraps the selection", edHtml().contains((String) c[1]));
        }
        ed("<p><b id=\"w\">bold</b></p>", "w"); run(EditorCommand.removeFormat());
        check("removeFormat strips formatting", !edHtml().contains("<b"));
        ed("<p><a id=\"w\" href=\"https://x.test/\">link</a></p>", "w"); run(EditorCommand.unlink());
        check("unlink removes the anchor", !edHtml().contains("<a"));
        Object[][] align = {{EditorCommand.justifyCenter(), "center"}, {EditorCommand.justifyFull(), "justify"},
                {EditorCommand.justifyLeft(), "left"}, {EditorCommand.justifyRight(), "right"}};
        for (Object[] c : align) {
            ed("<p id=\"w\">para</p>", "w");
            js("document.getElementById('w').style.textAlign = '" + ("left".equals(c[1]) ? "right" : "left") + "'");
            ed(edHtml(), null);
            run((EditorCommand) c[0]);
            check(c[0] + " sets text-align " + c[1], edHtml().contains("text-align: " + c[1]));
        }
        ed("<p id=\"w\">para</p>", "w"); run(EditorCommand.indent());
        String indented = edHtml();
        check("indent", indented.contains("blockquote") || indented.contains("margin"));
        ed(indented, null); run(EditorCommand.outdent());
        check("outdent", !edHtml().contains("blockquote"));
        ed("<p id=\"w\">item</p>", "w"); run(EditorCommand.insertOrderedList());
        check("insertOrderedList", edHtml().contains("<ol>"));
        ed("<p id=\"w\">item</p>", "w"); run(EditorCommand.insertUnorderedList());
        check("insertUnorderedList", edHtml().contains("<ul>"));

        edCaretAtEnd("<p>start</p>"); run(EditorCommand.insertText("added"));
        check("insertText", edHtml().contains("startadded"));
        edCaretAtEnd("<p>start</p>"); run(EditorCommand.insertHtml("<em>html</em>"));
        check("insertHtml", edHtml().contains("<em>html</em>"));
        edCaretAtEnd("<p>start</p>"); run(EditorCommand.insertImage("https://example.test/i.png"));
        check("insertImage", edHtml().contains("<img src=\"https://example.test/i.png\""));
        edCaretAtEnd("<p>start</p>"); run(EditorCommand.insertNewLine());
        check("insertNewLine", edHtml().contains("<br>"));
        edCaretAtEnd("<p>start</p>"); run(EditorCommand.insertParagraph());
        check("insertParagraph", ((Number) js("document.querySelectorAll('#ed p, #ed div').length")).intValue() >= 2);
        edCaretAtEnd("<p>start</p>"); run(EditorCommand.insertTab());
        check("insertTab", edHtml().contains("\t"));

        ed("<p>needle in haystack</p>", null);
        js("getSelection().collapse(document.getElementById('ed'), 0); 1");
        run(EditorCommand.findText("haystack"));
        check("findText selects the match", "haystack".equals(js("getSelection().toString()")));
        ed("<p id=\"w\">selected</p>", "w"); run(EditorCommand.unselect());
        check("unselect clears the selection", "".equals(js("getSelection().toString()")));
        ed("<p>all of it</p>", null); js("getSelection().collapse(document.getElementById('ed'), 0); 1");
        run(EditorCommand.selectAll());
        check("selectAll selects the editable content", String.valueOf(js("getSelection().toString()")).contains("all of it"));
    }

    private static void clipboardCommands() throws Exception {
        ta("cut me here", 0, 3); run(EditorCommand.cut());
        check("cut removes the selection", taValue().equals(" me here"));
        ta(" me here", 0, 0); run(EditorCommand.paste());
        check("paste inserts the cut text", taValue().equals("cut me here"));
        ta("copy this", 0, 4); run(EditorCommand.copy());
        ta("x", 1, 1); run(EditorCommand.paste());
        check("copy then paste", taValue().equals("xcopy"));
    }

    private static void deleteAndUndo() throws Exception {
        ta("remove", 0, 3); run(EditorCommand.delete());
        check("delete removes the selection", taValue().equals("ove"));
        run(EditorCommand.undo());
        check("undo restores", taValue().equals("remove"));
        run(EditorCommand.redo());
        check("redo re-applies", taValue().equals("ove"));
    }

    private static java.awt.datatransfer.Clipboard systemClipboard() {
        return java.awt.Toolkit.getDefaultToolkit().getSystemClipboard();
    }

    private static String clipboard() throws Exception {
        java.awt.datatransfer.Clipboard board = systemClipboard();
        return board.isDataFlavorAvailable(java.awt.datatransfer.DataFlavor.stringFlavor)
                ? (String) board.getData(java.awt.datatransfer.DataFlavor.stringFlavor) : "";
    }

    private static void restoreClipboard(String text) {
        java.awt.datatransfer.StringSelection selection = new java.awt.datatransfer.StringSelection(text);
        systemClipboard().setContents(selection, selection);
    }

    public static void main(String[] args) throws Exception {
        check("findText(\"\") IAE", throwsIae(() -> EditorCommand.findText("")));
        check("createLink(blank) IAE", throwsIae(() -> EditorCommand.createLink(" ")));
        check("backgroundColor(blank) IAE", throwsIae(() -> EditorCommand.backgroundColor("  ")));
        check("name() and value() of a valued command", EditorCommand.createLink("https://a.test/").name() == EditorCommand.Name.CREATE_LINK
                && EditorCommand.createLink("https://a.test/").value().equals("https://a.test/"));
        check("value() of a command without a value is empty", EditorCommand.bold().value().isEmpty());
        // 9.5.0 (checked against the jar): Name.value() is the Chromium editor command name
        check("Name.value() as in 9.5.0", EditorCommand.Name.BOLD.value().equals("Bold") && EditorCommand.Name.BACKGROUND_COLOR.value().equals("BackColor")
                && EditorCommand.Name.DELETE_WORD_BACKWARD.value().equals("DeleteWordBackward") && EditorCommand.Name.INSERT_NEW_LINE.value().equals("InsertNewLine")
                && EditorCommand.Name.values().length == 65);

        Path page = Files.createDirectories(Path.of(System.getProperty("user.home"), "Temp", "vlx-webview-editor-commands"))
                .resolve("page.html");
        Files.writeString(page, """
                <!doctype html><meta charset="utf-8"><title>edit</title>
                <body style="margin:0"><textarea id="ta" rows="5" cols="40"></textarea>
                <div id="ed" contenteditable="true" style="min-height:40px"></div>
                <div style="height:5000px"></div></body>
                """);
        // cut/copy/paste go through the system clipboard. On macOS (the developer's own machine) they are skipped
        // unless -Dvlxb.clipboard=true; on the Windows and Linux test machines the clipboard text is saved and restored.
        boolean useClipboard = !System.getProperty("os.name").startsWith("Mac") || Boolean.getBoolean("vlxb.clipboard");
        String savedClipboard = useClipboard ? clipboard() : null;
        CompletableFuture<Void> loaded = new CompletableFuture<>();
        Browser browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url(page.toUri().toString()).size(600, 400)
                .listener(event -> { if (event instanceof BrowserEvent.LoadFinished) loaded.complete(null); })
                .build());
        try {
            loaded.get(30, TimeUnit.SECONDS);
            browser.setFocus(true).get(5, TimeUnit.SECONDS);
            frame = browser.mainFrame().orElseThrow();
            textCommands();
            formatCommands();
            if (useClipboard) clipboardCommands();
            else System.out.println("SKIP cut/copy/paste: they would touch the system clipboard (-Dvlxb.clipboard=true to run)");
            deleteAndUndo();
            scrollCommands();
        } finally {
            browser.close();
            if (useClipboard) restoreClipboard(savedClipboard);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }

    private static boolean throwsIae(Runnable action) {
        try { action.run(); return false; }
        catch (IllegalArgumentException expected) { return true; }
    }
}
