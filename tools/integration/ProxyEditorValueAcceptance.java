package io.vlinx.webview.integration;

import io.vlinx.webview.frame.EditorCommand;
import io.vlinx.webview.net.ProxyConfig;
import java.util.List;
import java.util.function.Function;

/** Pure configuration and command boundaries; never applies a proxy or edits a page. */
public final class ProxyEditorValueAcceptance {
    private static int checks;
    private static void check(String label, boolean ok) {
        if (!ok) throw new AssertionError(label);
        checks++; System.out.println("PASS " + label);
    }
    private static void rejects(String label, Runnable action) {
        try { action.run(); throw new AssertionError(label); }
        catch (IllegalArgumentException expected) { check(label, true); }
    }
    public static void main(String[] args) {
        List<Function<String, EditorCommand>> factories = List.of(
                EditorCommand::backgroundColor, EditorCommand::foregroundColor,
                EditorCommand::insertImage, EditorCommand::insertHtml, EditorCommand::createLink);
        for (int i = 0; i < factories.size(); i++) {
            Function<String, EditorCommand> factory = factories.get(i);
            rejects("command " + i + " empty", () -> factory.apply(""));
            rejects("command " + i + " blank", () -> factory.apply(" \t\n"));
            check("command " + i + " exact nonblank payload", factory.apply(" owned ").value().equals(" owned "));
        }
        rejects("find empty", () -> EditorCommand.findText(""));
        check("find spaces preserved", EditorCommand.findText("  ").value().equals("  "));
        check("find tab/newline preserved", EditorCommand.findText("\t\n").value().equals("\t\n"));
        for (String rules : List.of("", " \t\n")) {
            rejects("custom single blank", () -> ProxyConfig.custom(rules));
            rejects("custom pair blank", () -> ProxyConfig.custom(rules, ""));
            rejects("custom record blank", () -> new ProxyConfig.Custom(rules, ""));
        }
        String rules = "http=owned:80;https=other:443";
        String exceptions = "*.owned,.example,<local>";
        check("rules and comma exceptions preserved", ProxyConfig.custom(rules, exceptions).rules().equals(rules)
                && ProxyConfig.custom(rules, exceptions).bypassList().equals(exceptions));
        check("single rules default exceptions empty", ProxyConfig.custom(rules).bypassList().isEmpty());
        check("explicit empty exceptions allowed", new ProxyConfig.Custom(rules, "").bypassList().isEmpty());
        for (String url : List.of("", " \t", "owned.pac", "./owned.pac", "/tmp/owned.pac",
                "C:/owned.pac", "C:\\owned.pac", "file:///tmp/owned.pac", "https://bad url/owned.pac")) {
            rejects("PAC rejects " + url, () -> ProxyConfig.pacScript(url));
        }
        try { ProxyConfig.pacScript(null); throw new AssertionError("PAC null"); }
        catch (NullPointerException expected) { check("PAC null rejected", true); }
        for (String url : List.of("https://owned.invalid/owned.pac", "http://owned.invalid/owned.pac")) {
            check("PAC exact URL retained", ProxyConfig.pacScript(url).pacUrl().equals(url));
        }
        System.out.println("RESULT " + checks + "/0");
    }
}
