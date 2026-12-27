package io.vlinx.webview.integration;

import io.vlinx.webview.net.*;
import io.vlinx.webview.net.proxy.*;
import io.vlinx.webview.protocol.*;
import java.util.concurrent.CompletableFuture;

/** Named public proxy models and the existing request payload; no network or PAC access. */
public final class NamedProxyValueAcceptance {
    private static int checks;
    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        checks++; System.out.println("PASS " + name);
    }
    private static boolean rejects(Runnable action) {
        try { action.run(); return false; }
        catch (IllegalArgumentException expected) { return true; }
    }
    private static void payload(ProxyConfig config, int mode, String rules, String bypass, String url) {
        new Network((type, body) -> {
            BodyReader r = new BodyReader(body);
            check("public named config existing wire " + mode, type == MessageType.NET_PROXY
                    && r.i32() == mode && r.string().equals(rules) && r.string().equals(bypass)
                    && r.string().equals(url) && r.remaining() == 0);
            return CompletableFuture.completedFuture(Message.event(MessageType.OK, new byte[0]));
        }).setProxy(config).join();
    }
    public static void main(String[] args) {
        payload(SystemProxyConfig.newInstance(), 0, "", "", "");
        payload(DirectProxyConfig.newInstance(), 1, "", "", "");
        payload(AutoDetectProxyConfig.newInstance(), 2, "", "", "");
        String rules = "http=foopy:80;ftp=foopy2";
        String exceptions = "*foobar.com,.google.com,<local>";
        var one = CustomProxyConfig.newInstance(rules);
        check("single rules getter", one.proxyRules().equals(rules));
        check("single exceptions empty", one.exceptions().isEmpty());
        var two = CustomProxyConfig.newInstance(rules, exceptions);
        check("double rules unchanged", two.proxyRules().equals(rules));
        check("comma exceptions unchanged", two.exceptions().equals(exceptions));
        payload(two, 3, rules, exceptions, "");
        check("explicit empty exceptions", CustomProxyConfig.newInstance(rules, "").exceptions().isEmpty());
        for (String blank : new String[] {"", " ", "\t\n"}) {
            check("single blank rules " + checks, rejects(() -> CustomProxyConfig.newInstance(blank)));
            check("double blank rules " + checks, rejects(() -> CustomProxyConfig.newInstance(blank, exceptions)));
        }
        String url = "https://proxy.example.invalid/config.pac?version=1";
        var pac = UrlProxyConfig.newInstance(url);
        check("PAC URL getter unchanged", pac.proxyAutoConfigFileUrl().equals(url));
        payload(pac, 4, "", "", url);
        for (String invalid : new String[] {"", " ", "\t\n", "/tmp/config.pac", "config.pac", "C:\\tmp\\config.pac", "file:///tmp/config.pac"}) {
            check("invalid PAC input " + checks, rejects(() -> UrlProxyConfig.newInstance(invalid)));
        }
        boolean nullRejected;
        try { UrlProxyConfig.newInstance(null); nullRejected = false; }
        catch (NullPointerException expected) { nullRejected = true; }
        check("null PAC rejected", nullRejected);
        System.out.println("CHECKS=" + checks + " FAILURES=0");
        System.out.println("RESULT NAMED_PROXY_PASS");
    }
}
