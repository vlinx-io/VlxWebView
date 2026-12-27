package io.vlinx.webview.demo;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.net.AuthCredentials;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Diagnostic probe verifying which HTTP request types trigger CEF's {@code GetAuthCredentials}. */
public final class AuthProbe {

    public static void main(String[] args) throws Exception {
        java.nio.file.Path host = BrowserOptions.defaultHostExecutable();
        try (NetTestServer server = new NetTestServer()) {
            CompletableFuture<Void> loaded = new CompletableFuture<>();
            Browser browser = Browser.launch(BrowserOptions.builder()
                    .hostExecutable(host)
                    .url(server.url("/"))
                    .inheritHostOutput(true)
                    .listener(event -> {
                        if (event instanceof BrowserEvent.LoadFinished) {
                            loaded.complete(null);
                        }
                    })
                    .build());
            loaded.get(30, TimeUnit.SECONDS);

            AtomicInteger calls = new AtomicInteger();
            browser.network().setAuthHandler(challenge -> {
                calls.incrementAndGet();
                System.out.println(">>> Auth callback invoked: " + challenge);
                return AuthCredentials.of("vlx", "secret");
            }).get(5, TimeUnit.SECONDS);

            System.out.println("--- 1. Subresource fetch");
            browser.executeJavaScript("window.__r=null;"
                    + " fetch('/auth').then(r => r.text()).then(t => window.__r = t)"
                    + " .catch(e => window.__r = 'ERR ' + e);").get(10, TimeUnit.SECONDS);
            Thread.sleep(2000);
            System.out.println("fetch result: " + browser.executeJavaScript("String(window.__r)")
                    .get(10, TimeUnit.SECONDS) + ", callback count: " + calls.get());

            System.out.println("--- 2. XHR request");
            browser.executeJavaScript("window.__x=null;"
                    + " var x=new XMLHttpRequest(); x.open('GET','/auth?xhr=1');"
                    + " x.onload=function(){window.__x=x.status+':'+x.getAllResponseHeaders();};"
                    + " x.onerror=function(){window.__x='ERR';}; x.send();")
                    .get(10, TimeUnit.SECONDS);
            Thread.sleep(2000);
            System.out.println("XHR result: " + browser.executeJavaScript("String(window.__x)")
                    .get(10, TimeUnit.SECONDS) + ", callback count: " + calls.get());

            System.out.println("--- 3. Subframe iframe navigation");
            browser.executeJavaScript("var f=document.createElement('iframe');"
                    + " f.src='/auth?iframe=1'; document.body.appendChild(f);")
                    .get(10, TimeUnit.SECONDS);
            Thread.sleep(2500);
            System.out.println("callback count: " + calls.get());

            System.out.println("--- 4. Proxy authentication (407)");
            try (NetTestProxy proxy = new NetTestProxy(18745)) {
                browser.network().setProxy(io.vlinx.webview.net.ProxyConfig
                        .custom("127.0.0.1:18745", "<-loopback>")).get(5, TimeUnit.SECONDS);
                browser.navigate("http://example.invalid/proxied").get(5, TimeUnit.SECONDS);
                Thread.sleep(3000);
                System.out.println("Proxy sent " + proxy.challenges() + " 407 challenge(s), received "
                        + proxy.authorizations().size() + " Proxy-Authorization header(s), callback count: "
                        + calls.get());
                browser.network().setProxy(io.vlinx.webview.net.ProxyConfig.direct())
                        .get(5, TimeUnit.SECONDS);
            }

            System.out.println("--- 5. Top-level navigation");
            browser.navigate(server.url("/auth?top=1")).get(5, TimeUnit.SECONDS);
            Thread.sleep(2500);
            System.out.println("URL: " + browser.url() + ", callback count: " + calls.get());

            browser.close();
        }
    }

    private AuthProbe() {
    }
}
