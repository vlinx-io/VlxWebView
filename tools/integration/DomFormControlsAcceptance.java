package io.vlinx.webview.integration;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.dom.Document;
import io.vlinx.webview.dom.FormControlElement;
import io.vlinx.webview.dom.FormElement;
import io.vlinx.webview.dom.InputElement;
import io.vlinx.webview.dom.OptionElement;
import io.vlinx.webview.dom.SelectElement;
import io.vlinx.webview.frame.Frame;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** FormControlElement, FormElement, InputElement type checks, OptionElement and SelectElement on a real page. */
public final class DomFormControlsAcceptance {
    private static int checks;
    private static final AtomicReference<CompletableFuture<String>> LOAD = new AtomicReference<>(new CompletableFuture<>());

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static Object eval(Frame frame, String code) throws Exception {
        return frame.executeJavaScriptAsync(code).get(15, TimeUnit.SECONDS);
    }

    @SuppressWarnings("unchecked")
    private static <T> T byId(Document document, String id) {
        return (T) document.findElementById(id).orElseThrow();
    }

    private static void controls(Frame frame, Document d) throws Exception {
        InputElement text = byId(d, "text");
        check("enabled control", text.isEnabled());
        check("disabled control", !((FormControlElement) byId(d, "off")).isEnabled());
        check("input value() reads current value", "start".equals(text.value()));
        text.value("changed");
        check("input value(String) visible in page", "changed".equals(eval(frame, "document.getElementById('text').value")));
        check("value round trip", "changed".equals(text.value()));
        FormControlElement area = byId(d, "area");
        check("textarea value", "line".equals(area.value()));
        area.value("two\nlines");
        check("textarea value(String)", "two\nlines".equals(eval(frame, "document.getElementById('area').value")));
        FormControlElement select = byId(d, "single");
        check("select value is selected option's value", "b".equals(select.value()));
        select.value("c");
        check("select value(String) selects option", "c".equals(eval(frame, "document.getElementById('single').value")));
        check("form() for control inside a form", text.form().isPresent()
                && "main".equals(text.form().get().name()));
        check("form() via form attribute outside the form", ((FormControlElement) byId(d, "linked")).form().isPresent());
        check("form() empty for control outside any form", ((FormControlElement) byId(d, "loose")).form().isEmpty());
    }

    private static void forms(Frame frame, Document d) throws Exception {
        FormElement main = byId(d, "f");
        check("form name attribute", "main".equals(main.name()));
        check("form without name attribute is empty", "".equals(((FormElement) byId(d, "unnamed")).name()));
        check("name attribute, not a shadowing control named 'name'", "shadowed".equals(((FormElement) byId(d, "shadow")).name()));
        InputElement text = byId(d, "text");
        text.value("dirty");
        ((InputElement) byId(d, "box")).check();
        main.reset();
        check("reset restores default text value", "start".equals(text.value()));
        check("reset restores default checkbox state", !((InputElement) byId(d, "box")).isChecked());
        LOAD.set(new CompletableFuture<>());
        ((InputElement) byId(d, "text")).value("sent");
        main.submit();
        String url = LOAD.get().get(15, TimeUnit.SECONDS);
        System.out.println("OBSERVED submit navigated to " + url);
        check("submit sends the form (GET query carries the field)", url.contains("q=sent"));
    }

    private static void inputTypes(Document d) {
        InputElement box = byId(d, "box"), radio = byId(d, "radio"), email = byId(d, "email"),
                pass = byId(d, "pass"), file = byId(d, "file"), files = byId(d, "files"), text = byId(d, "text"),
                upper = byId(d, "upper");
        check("isCheckbox", box.isCheckbox() && !text.isCheckbox());
        check("isCheckbox with uppercase type attribute", upper.isCheckbox());
        check("isRadioButton", radio.isRadioButton() && !box.isRadioButton());
        check("isEmailField", email.isEmailField() && !text.isEmailField());
        check("isPasswordField", pass.isPasswordField() && !text.isPasswordField());
        check("isFile", file.isFile() && files.isFile() && !text.isFile());
        check("isMultipleFile only with multiple", files.isMultipleFile() && !file.isMultipleFile() && !text.isMultipleFile());
    }

    private static void options(Frame frame, Document d) throws Exception {
        SelectElement single = byId(d, "single2");
        OptionElement a = byId(d, "o-a"), b = byId(d, "o-b");
        check("isSelected reflects default selection", b.isSelected() && !a.isSelected());
        a.select();
        check("select() selects and single select drops the other", a.isSelected() && !b.isSelected()
                && "a".equals(eval(frame, "document.getElementById('single2').value")));
        b.select();
        b.unselect();
        // HTML: a size-1 single select with nothing selected falls back to its first option.
        check("unselect() clears the option (single select falls back to first)", !b.isSelected() && a.isSelected());
        SelectElement multi = byId(d, "multi");
        OptionElement m1 = byId(d, "m-1"), m2 = byId(d, "m-2");
        m1.select();
        m2.select();
        check("multiple select keeps both selected", m1.isSelected() && m2.isSelected());
        m1.unselect();
        check("unselect in multiple select keeps the other", !m1.isSelected() && m2.isSelected());
        check("isMultiple true/false", multi.isMultiple() && !single.isMultiple());
        single.multiple(true);
        check("multiple(true) sets the attribute", single.isMultiple()
                && Boolean.TRUE.equals(eval(frame, "document.getElementById('single2').hasAttribute('multiple')")));
        single.multiple(false);
        check("multiple(false) removes the attribute", !single.isMultiple()
                && Boolean.FALSE.equals(eval(frame, "document.getElementById('single2').hasAttribute('multiple')")));
    }

    public static void main(String[] args) throws Exception {
        Path page = Files.createDirectories(Path.of(System.getProperty("user.home"), "Temp", "vlx-webview-dom-forms"))
                .resolve("page.html");
        Files.writeString(page, """
                <!doctype html><meta charset="utf-8"><title>forms</title>
                <form id="f" name="main" action="page.html" method="get">
                  <input id="text" name="q" value="start">
                  <input id="off" disabled>
                  <textarea id="area">line</textarea>
                  <select id="single"><option value="a">A</option><option value="b" selected>B</option><option value="c">C</option></select>
                  <input id="box" type="checkbox"><input id="upper" type="CHECKBOX"><input id="radio" type="radio">
                  <input id="email" type="email"><input id="pass" type="password">
                  <input id="file" type="file"><input id="files" type="file" multiple>
                </form>
                <input id="linked" form="f"><input id="loose">
                <form id="unnamed"></form>
                <form id="shadow" name="shadowed"><input name="name"></form>
                <select id="single2"><option id="o-a" value="a">A</option><option id="o-b" value="b" selected>B</option></select>
                <select id="multi" multiple><option id="m-1">1</option><option id="m-2">2</option></select>
                """);
        Browser browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url(page.toUri().toString()).size(600, 400)
                .listener(event -> {
                    if (event instanceof BrowserEvent.LoadFinished finished) LOAD.get().complete(finished.url());
                })
                .build());
        try {
            LOAD.get().get(30, TimeUnit.SECONDS);
            Frame frame = browser.mainFrame().orElseThrow();
            Document d = frame.document().orElseThrow();
            controls(frame, d);
            inputTypes(d);
            options(frame, d);
            forms(frame, d);
        } finally {
            browser.close();
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
