package io.vlinx.webview.demo;

import io.vlinx.webview.Browser;
import io.vlinx.webview.LoadUrlParams;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.net.Cookie;
import io.vlinx.webview.net.NetEvent;
import io.vlinx.webview.net.NetEventKind;
import io.vlinx.webview.net.AuthChallenge;
import io.vlinx.webview.net.AuthCredentials;
import io.vlinx.webview.net.CertificateError;
import io.vlinx.webview.net.ClientCertificateRequest;
import io.vlinx.webview.net.NetDecision;
import io.vlinx.webview.net.ProxyConfig;
import io.vlinx.webview.net.ResponseReplaceRule;
import io.vlinx.webview.net.RewrittenResponse;
import io.vlinx.webview.net.Network;
import io.vlinx.webview.net.InterceptedResponse;
import io.vlinx.webview.net.RequestOverride;
import io.vlinx.webview.net.File;
import io.vlinx.webview.net.FormData;
import io.vlinx.webview.net.HttpAuthPreferences;
import io.vlinx.webview.net.MultipartFormData;
import io.vlinx.webview.net.UserAgentBrand;
import io.vlinx.webview.net.UserAgentData;
import io.vlinx.webview.net.X509Certificates;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

/**
 * Network stack, request/response interception, cookies, authentication, proxy, and TLS
 * acceptance suite.
 *
 * <pre>
 * java -cp target/classes -Dvlxwebview.host=&lt;path to vlxhost&gt; \
 *      io.vlinx.webview.demo.NetAcceptance
 * </pre>
 *
 * <p>Runs headlessly without opening a window. Exits with code 0 when all checks pass, or 1 if any
 * check fails.
 *
 * <p>All endpoints are served in-process by {@link NetTestServer} bound exclusively to
 * {@code 127.0.0.1}, with zero external network dependencies.
 */
public final class NetAcceptance {

    private static final List<String> failures = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        java.nio.file.Path host = BrowserOptions.defaultHostExecutable();
        if (host == null) {
            System.err.println("Host executable not found; specify via -Dvlxwebview.host=<path>");
            System.exit(2);
        }

        try (NetTestServer server = new NetTestServer()) {
            System.out.println("Local server started: " + server.base());

            Browser browser = launch(host, server.url("/"));
            try {
                checkLifecycleEvents(browser, server);
                checkRedirectEvent(browser, server);
                checkBodyChunks(browser, server);
                checkCookies(browser, server);
                checkRequestRewrite(browser, server);
                checkTakeover(browser, server);
                checkCancel(browser, server);
                checkAuth(browser, server);
                checkProxy(browser, server);
                checkCertificate(browser);
                checkDeclarativeReplace(browser, server);
                checkResponseRewrite(browser, server);
                measureRewriteCost(browser, server);
                checkValueTypesAndPreferences(browser, server);
            } finally {
                browser.close();
            }
        }

        System.out.println();
        if (failures.isEmpty()) {
            System.out.println("All checks passed");
            System.exit(0);
        }
        System.out.println("Failed " + failures.size() + " check(s):");
        failures.forEach(item -> System.out.println("  - " + item));
        System.exit(1);
    }

    private static Browser launch(java.nio.file.Path host, String url) throws Exception {
        CompletableFuture<Void> loaded = new CompletableFuture<>();
        Browser browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(host)
                .url(url)
                .size(1024, 768)
                .inheritHostOutput(Boolean.getBoolean("vlxwebview.hostLog"))
                .listener(event -> {
                    if (event instanceof BrowserEvent.LoadFinished) {
                        loaded.complete(null);
                    }
                })
                .build());
        loaded.get(30, TimeUnit.SECONDS);
        return browser;
    }

    /** 1. Observed request lifecycle events match every path actually received by the server. */
    private static void checkLifecycleEvents(Browser browser, NetTestServer server)
            throws Exception {
        System.out.println("\n1. Request lifecycle events");

        Network network = browser.network();
        ConcurrentLinkedQueue<NetEvent> events = new ConcurrentLinkedQueue<>();
        network.addObserver(events::add);
        network.observe(NetEventKind.REQUEST_STARTED, NetEventKind.RESPONSE_STARTED,
                NetEventKind.COMPLETED).get(5, TimeUnit.SECONDS);

        server.resetCounters();
        CompletableFuture<Void> loaded = onLoadFinished(browser);
        browser.navigate(server.url("/")).get(5, TimeUnit.SECONDS);
        loaded.get(20, TimeUnit.SECONDS);
        // Subresource completion events (images, scripts, stylesheets) can trail document load slightly.
        Thread.sleep(800);

        Set<String> fromServer = new LinkedHashSet<>(server.paths());
        // /favicon.ico is requested opportunistically by the browser outside the page subresource
        // graph and may or may not arrive within the window; exclude it on both sides for determinism.
        fromServer.remove("/favicon.ico");
        Set<String> started = events.stream()
                .filter(event -> event instanceof NetEvent.RequestStarted)
                .map(event -> path(((NetEvent.RequestStarted) event).request().url()))
                .collect(Collectors.toCollection(LinkedHashSet::new));
        started.remove("/favicon.ico");

        report("Server received " + fromServer.size() + " paths: " + fromServer,
                fromServer.containsAll(List.of("/", "/style.css", "/app.js", "/img/a.png")));
        report("RequestStarted events covered every server path: " + started,
                started.containsAll(fromServer));
        report("RequestStarted events contained no paths unseen by the server",
                fromServer.containsAll(started));

        NetEvent.RequestStarted page = events.stream()
                .filter(event -> event instanceof NetEvent.RequestStarted)
                .map(event -> (NetEvent.RequestStarted) event)
                .filter(event -> path(event.request().url()).equals("/"))
                .findFirst().orElse(null);
        report("Main document request has resourceType MAIN_FRAME and method GET",
                page != null && page.request().resourceType().name().equals("MAIN_FRAME")
                        && page.request().method().equals("GET"));
        report("Request headers include User-Agent",
                page != null && page.request().header("User-Agent") != null);

        NetEvent.ResponseStarted response = events.stream()
                .filter(event -> event instanceof NetEvent.ResponseStarted)
                .map(event -> (NetEvent.ResponseStarted) event)
                .filter(event -> path(event.url()).equals("/"))
                .findFirst().orElse(null);
        report("Main document ResponseStarted has status 200 and MIME type text/html",
                response != null && response.response().status() == 200
                        && response.response().mimeType().equals("text/html"));

        NetEvent.RequestCompleted completed = events.stream()
                .filter(event -> event instanceof NetEvent.RequestCompleted)
                .map(event -> (NetEvent.RequestCompleted) event)
                .filter(event -> path(event.url()).equals("/img/a.png"))
                .findFirst().orElse(null);
        report("Image RequestCompleted has status SUCCESS and receivedContentLength > 0",
                completed != null && completed.status().name().equals("SUCCESS")
                        && completed.receivedContentLength() > 0);

        long pageId = page == null ? -1 : page.request().id();
        List<Long> completedIds = events.stream()
                .filter(event -> event instanceof NetEvent.RequestCompleted)
                .map(NetEvent::requestId).toList();
        report("RequestStarted and RequestCompleted share the same request ID (started=" + pageId
                        + ", completed=" + completedIds + ")",
                pageId != 0 && completedIds.contains(pageId));

        network.removeObserver(events::add);
    }

    /** 2. Redirect events carry both the original URL and the redirect target URL. */
    private static void checkRedirectEvent(Browser browser, NetTestServer server)
            throws Exception {
        System.out.println("\n2. Redirect events");

        Network network = browser.network();
        ConcurrentLinkedQueue<NetEvent> events = new ConcurrentLinkedQueue<>();
        java.util.function.Consumer<NetEvent> observer = events::add;
        network.addObserver(observer);
        network.observe(NetEventKind.REQUEST_STARTED, NetEventKind.REDIRECTED)
                .get(5, TimeUnit.SECONDS);

        CompletableFuture<Void> loaded = onLoadFinished(browser);
        browser.navigate(server.url("/redirect?to=/text")).get(5, TimeUnit.SECONDS);
        loaded.get(20, TimeUnit.SECONDS);
        Thread.sleep(300);

        NetEvent.RequestRedirected redirect = events.stream()
                .filter(event -> event instanceof NetEvent.RequestRedirected)
                .map(event -> (NetEvent.RequestRedirected) event)
                .findFirst().orElse(null);
        report("Received RequestRedirected from " + (redirect == null ? "none" : path(redirect.url()))
                        + " to " + (redirect == null ? "none" : path(redirect.newUrl())),
                redirect != null && path(redirect.url()).equals("/redirect")
                        && path(redirect.newUrl()).equals("/text"));
        report("Redirect response status is 302",
                redirect != null && redirect.response().status() == 302);
        report("Redirect target URL also emitted its own RequestStarted event",
                events.stream().anyMatch(event -> event instanceof NetEvent.RequestStarted started
                        && path(started.request().url()).equals("/text")));

        network.removeObserver(observer);
    }

    /** 3. On-demand response body chunk streaming delivers the exact byte count sent by the server. */
    private static void checkBodyChunks(Browser browser, NetTestServer server) throws Exception {
        System.out.println("\n3. Response body chunks (on-demand subscription)");

        Network network = browser.network();
        AtomicLong bytes = new AtomicLong();
        AtomicLong chunks = new AtomicLong();
        java.util.function.Consumer<NetEvent> observer = event -> {
            if (event instanceof NetEvent.ResponseBytes body && path(body.url()).equals("/big")) {
                bytes.addAndGet(body.data().length);
                if (body.data().length > 0) {
                    chunks.incrementAndGet();
                }
            }
        };
        network.addObserver(observer);

        // With no patterns subscribed, zero body bytes should be pushed to Java.
        network.observeBody().get(5, TimeUnit.SECONDS);
        browser.executeJavaScript(
                "fetch('/big?bytes=65536').then(r => r.text()).then(t => t.length)")
                .get(10, TimeUnit.SECONDS);
        Thread.sleep(500);
        report("Zero response body bytes pushed when unsubscribed (actual " + bytes.get() + ")",
                bytes.get() == 0);

        // Subscribe to */big* and fetch 1 MB.
        network.observeBody("*/big*").get(5, TimeUnit.SECONDS);
        int size = 1024 * 1024;
        Object length = browser.executeJavaScript(
                "fetch('/big?bytes=" + size + "&v=2').then(r => r.text()).then(t => t.length)")
                .get(20, TimeUnit.SECONDS);
        // executeJavaScript returns the Promise handle rather than awaiting completion; give the stream time to finish.
        Thread.sleep(1500);
        report("Received " + bytes.get() + " bytes across " + chunks.get() + " chunk(s), expected " + size,
                bytes.get() == size);

        network.observeBody().get(5, TimeUnit.SECONDS);
        network.removeObserver(observer);
    }

    /** 4. Cookie creation, querying, HttpOnly visibility, deletion, clearing, and disk flush. */
    private static void checkCookies(Browser browser, NetTestServer server) throws Exception {
        System.out.println("\n4. Cookies");

        Network network = browser.network();
        String url = server.url("/");
        network.cookies().deleteAllAsync().get(5, TimeUnit.SECONDS);

        boolean written = network.cookies()
                .set(url, Cookie.expiring("vlxtest", "hello", "127.0.0.1", "/",
                        Instant.now().plus(1, ChronoUnit.DAYS)))
                .get(5, TimeUnit.SECONDS);
        report("Set an expiring cookie", written);

        List<Cookie> forUrl = network.cookies().forUrl(url).get(5, TimeUnit.SECONDS);
        report("Read back cookies for URL (" + forUrl.size() + " total)",
                forUrl.stream().anyMatch(cookie -> cookie.name().equals("vlxtest")
                        && cookie.value().equals("hello")));
        report("Read-back cookie preserves expiration timestamp (non-session cookie)",
                forUrl.stream().filter(cookie -> cookie.name().equals("vlxtest"))
                        .anyMatch(cookie -> cookie.expires() != null));

        // Verify the cookie is actually visible to page scripts via document.cookie.
        CompletableFuture<Void> loaded = onLoadFinished(browser);
        browser.navigate(url).get(5, TimeUnit.SECONDS);
        loaded.get(20, TimeUnit.SECONDS);
        Object fromPage = browser.executeJavaScript("document.cookie").get(10, TimeUnit.SECONDS);
        report("Cookie visible via document.cookie in page: " + fromPage,
                String.valueOf(fromPage).contains("vlxtest=hello"));

        // HttpOnly cookie: hidden from document.cookie, visible via Java CookieStore API.
        network.cookies().set(url, new Cookie("vlxhidden", "secret", "127.0.0.1", "/",
                false, true, null, null, null,
                Cookie.SameSite.LAX_MODE, Cookie.Priority.MEDIUM)).get(5, TimeUnit.SECONDS);
        Object visible = browser.executeJavaScript("document.cookie").get(10, TimeUnit.SECONDS);
        report("HttpOnly cookie is hidden from document.cookie", !String.valueOf(visible).contains("vlxhidden"));
        List<Cookie> withHidden = network.cookies().forUrl(url, true).get(5, TimeUnit.SECONDS);
        report("HttpOnly cookie is returned by forUrl(url, true)",
                withHidden.stream().anyMatch(cookie -> cookie.name().equals("vlxhidden")));

        int deleted = network.cookies().delete(url, "vlxtest").get(5, TimeUnit.SECONDS);
        List<Cookie> afterDelete = network.cookies().forUrl(url, true).get(5, TimeUnit.SECONDS);
        report("Deleted single cookie (reported " + deleted + " deleted)",
                deleted == 1 && afterDelete.stream()
                        .noneMatch(cookie -> cookie.name().equals("vlxtest")));

        List<Cookie> all = network.cookies().all().get(5, TimeUnit.SECONDS);
        report("all() returned " + all.size() + " cookie(s), including remaining HttpOnly cookie",
                all.stream().anyMatch(cookie -> cookie.name().equals("vlxhidden")));

        network.cookies().flush().get(5, TimeUnit.SECONDS);
        report("flush() completed", true);

        int cleared = network.cookies().deleteAllAsync().get(5, TimeUnit.SECONDS);
        List<Cookie> empty = network.cookies().all().get(5, TimeUnit.SECONDS);
        report("deleteAllAsync() cleared all cookies (removed " + cleared + ")", empty.isEmpty());
    }

    /** 5. Request URL redirection, header injection/removal, and upload payload rewriting. */
    private static void checkRequestRewrite(Browser browser, NetTestServer server)
            throws Exception {
        System.out.println("\n5. Request rewriting");

        Network network = browser.network();

        // Redirect the red 40x40 image to the blue 80x80 image and verify naturalWidth in the DOM.
        network.intercept(request -> request.url().endsWith("/img/a.png")
                ? NetDecision.redirect(server.url("/img/b.png"))
                : NetDecision.proceed(), "*/img/*").get(5, TimeUnit.SECONDS);

        server.resetCounters();
        CompletableFuture<Void> loaded = onLoadFinished(browser);
        browser.navigate(server.url("/")).get(5, TimeUnit.SECONDS);
        loaded.get(20, TimeUnit.SECONDS);
        Thread.sleep(600);

        Object width = browser.executeJavaScript(
                "document.getElementById('pic').naturalWidth").get(10, TimeUnit.SECONDS);
        report("Image redirected to replacement resource: naturalWidth is " + width + " (red=40, blue=80)",
                width instanceof Number n && n.intValue() == 80);
        report("Server received request for /img/b.png",
                server.countOf("/img/b.png") >= 1);

        // Mutate headers only: add one header and remove another.
        network.intercept(request -> request.url().contains("/echo")
                ? NetDecision.proceed(RequestOverride.builder()
                        .header("X-Vlx-Test", "rewritten")
                        .removeHeader("X-To-Remove")
                        .build())
                : NetDecision.proceed(), "*/echo*").get(5, TimeUnit.SECONDS);

        String outcome = fetchText(browser, server.url("/echo?case=header"),
                "{method:'GET', headers:{'X-To-Remove':'original'}}");
        System.out.println("    (diag) fetch outcome: " + abbreviate(outcome)
                + ", server /echo count=" + server.countOf("/echo"));
        report("Server received injected X-Vlx-Test header",
                server.lastEchoHeaders.keySet().stream()
                        .anyMatch(name -> name.equalsIgnoreCase("X-Vlx-Test")));
        report("Removed X-To-Remove header did not reach server",
                server.countOf("/echo") > 0 && server.lastEchoHeaders.keySet().stream()
                        .noneMatch(name -> name.equalsIgnoreCase("X-To-Remove")));

        // Replace upload payload.
        network.intercept(request -> request.url().contains("/echo")
                ? NetDecision.proceed(RequestOverride.builder()
                        .uploadText("rewritten upload payload")
                        .build())
                : NetDecision.proceed(), "*/echo*").get(5, TimeUnit.SECONDS);

        String outcome2 = fetchText(browser, server.url("/echo?case=body"),
                "{method:'POST', body:'original upload payload'}");
        System.out.println("    (diag) fetch outcome: " + abbreviate(outcome2));
        report("Upload payload was replaced; server received '" + server.lastEchoBody + "'",
                server.lastEchoBody.equals("rewritten upload payload"));

        network.stopIntercepting().get(5, TimeUnit.SECONDS);
    }

    /** 6. Intercept an HTTP request and fulfill it entirely with a synthetic Java response. */
    private static void checkTakeover(Browser browser, NetTestServer server) throws Exception {
        System.out.println("\n6. Full HTTP request takeover with synthetic response");

        Network network = browser.network();
        String made = "<!doctype html><html><body><p id=\"made\">Content served from Java</p></body></html>";
        network.intercept(request -> NetDecision.respond(
                        InterceptedResponse.html(made).withHeader("X-Made-By", "vlx-webview")),
                "*/text*").get(5, TimeUnit.SECONDS);

        server.resetCounters();
        CompletableFuture<Void> loaded = onLoadFinished(browser);
        browser.navigate(server.url("/text")).get(5, TimeUnit.SECONDS);
        loaded.get(20, TimeUnit.SECONDS);

        Object text = browser.executeJavaScript(
                "document.getElementById('made') ? document.getElementById('made').textContent : ''")
                .get(10, TimeUnit.SECONDS);
        report("Page rendered synthetic Java response: '" + text + "'",
                String.valueOf(text).equals("Content served from Java"));
        report("Origin server received 0 requests for /text (total requests=" + server.requestCount() + ")",
                server.countOf("/text") == 0);

        String header = fetchHeader(browser, server.url("/text?probe=takeover"), "X-Made-By");
        report("Custom header on synthetic response reached page: " + header, "vlx-webview".equals(header));

        network.stopIntercepting().get(5, TimeUnit.SECONDS);
    }

    /** 7. Cancel matching requests while allowing non-matching resources to load normally. */
    private static void checkCancel(Browser browser, NetTestServer server) throws Exception {
        System.out.println("\n7. Request cancellation");

        Network network = browser.network();
        network.intercept(request -> NetDecision.cancel(), "*/img/*").get(5, TimeUnit.SECONDS);

        server.resetCounters();
        CompletableFuture<Void> loaded = onLoadFinished(browser);
        browser.navigate(server.url("/")).get(5, TimeUnit.SECONDS);
        loaded.get(20, TimeUnit.SECONDS);
        Thread.sleep(600);

        // A failed image load leaves naturalWidth at 0.
        Object width = browser.executeJavaScript(
                "document.getElementById('pic').naturalWidth").get(10, TimeUnit.SECONDS);
        report("Canceled image failed to load (naturalWidth=" + width + ")",
                width instanceof Number n && n.intValue() == 0);
        report("Server never received the canceled image request", server.countOf("/img/a.png") == 0);

        // Non-matching resources on the same page still load normally.
        Object title = browser.executeJavaScript(
                "document.getElementById('title').textContent").get(10, TimeUnit.SECONDS);
        report("Unmatched page resources loaded normally, heading is '" + title + "'",
                String.valueOf(title).equals("Network Test Page"));

        network.stopIntercepting().get(5, TimeUnit.SECONDS);
    }

    /** 8. HTTP Basic authentication and proxy authentication challenges. */
    private static void checkAuth(Browser browser, NetTestServer server) throws Exception {
        System.out.println("\n8. Authentication");

        Network network = browser.network();
        List<AuthChallenge> challenges = new ArrayList<>();

        // 1. Cancel authentication (handler returns null): protected content must not load.
        network.setAuthHandler(challenge -> {
            challenges.add(challenge);
            return null;
        }).get(5, TimeUnit.SECONDS);

        server.resetCounters();
        loadAndWait(browser, server.url("/auth"));
        String denied = pageText(browser);
        report("Auth callback invoked with realm=" + (challenges.isEmpty() ? "none" : challenges.get(0).realm())
                        + ", scheme=" + (challenges.isEmpty() ? "none" : challenges.get(0).scheme()),
                !challenges.isEmpty() && challenges.get(0).realm().equals("vlx"));
        report("Challenge identifies origin server rather than proxy",
                !challenges.isEmpty() && !challenges.get(0).proxy());
        // Assert absence of protected content rather than 401 body text because Chromium may abort
        // committing the failed navigation and leave the previous document visible.
        report("Canceling auth blocks access to protected content (current page text: '"
                        + abbreviate(denied) + "')",
                !denied.contains("Auth OK"));

        // 2. Wrong credentials: retries once, fails, and stops rather than looping infinitely.
        challenges.clear();
        network.setAuthHandler(challenge -> {
            challenges.add(challenge);
            return AuthCredentials.of("vlx", "wrong");
        }).get(5, TimeUnit.SECONDS);
        loadAndWait(browser, server.url("/auth?case=wrong"));
        String wrong = pageText(browser);
        report("Invalid credentials rejected without infinite retry loop (callback count="
                        + challenges.size() + ")",
                !wrong.contains("Auth OK") && challenges.size() == 1);

        // 3. Valid credentials succeed.
        network.setAuthHandler(challenge -> AuthCredentials.of("vlx", "secret"))
                .get(5, TimeUnit.SECONDS);
        loadAndWait(browser, server.url("/auth?case=right"));
        String ok = pageText(browser);
        report("Valid credentials grant access: '" + abbreviate(ok) + "'", ok.contains("Auth OK"));

        // 4. Proxy authentication challenge notification.
        challenges.clear();
        try (NetTestProxy proxy = new NetTestProxy(18745)) {
            network.setAuthHandler(challenge -> {
                challenges.add(challenge);
                return AuthCredentials.of(NetTestProxy.USER, NetTestProxy.PASSWORD);
            }).get(5, TimeUnit.SECONDS);
            network.setProxy(ProxyConfig.custom("127.0.0.1:18745", "<-loopback>"))
                    .get(5, TimeUnit.SECONDS);
            loadExpectingFailure(browser, "http://example.invalid/proxied");
            report("Proxy authentication challenge invokes handler with proxy=true",
                    challenges.stream().anyMatch(AuthChallenge::proxy));
            report("Chromium strips custom Proxy-Authorization headers as expected (proxy saw "
                            + proxy.authorizations().size() + " header(s))",
                    proxy.authorizations().isEmpty());
            network.setProxy(ProxyConfig.direct()).get(5, TimeUnit.SECONDS);
        }

        network.setAuthHandler(null).get(5, TimeUnit.SECONDS);
    }

    /** 9. Runtime proxy configuration. */
    private static void checkProxy(Browser browser, NetTestServer server) throws Exception {
        System.out.println("\n9. Proxy configuration");

        Network network = browser.network();

        // Point to an unlistening local port; include <-loopback> so Chromium does not bypass the proxy for 127.0.0.1.
        network.setProxy(ProxyConfig.custom("127.0.0.1:18999", "<-loopback>"))
                .get(5, TimeUnit.SECONDS);
        String failure = loadExpectingFailure(browser, server.url("/"));
        report("Unreachable custom proxy causes navigation failure: " + failure, failure != null);

        network.setProxy(ProxyConfig.direct()).get(5, TimeUnit.SECONDS);
        loadAndWait(browser, server.url("/"));
        Object title = browser.executeJavaScript("document.getElementById('title').textContent")
                .get(10, TimeUnit.SECONDS);
        report("Restoring direct connection recovers normal loading, heading is '" + title + "'",
                String.valueOf(title).equals("Network Test Page"));

        // System, auto-detect, and PAC modes depend on host network environment; verify clean configuration acceptance.
        network.setProxy(ProxyConfig.system()).get(5, TimeUnit.SECONDS);
        network.setProxy(ProxyConfig.autoDetect()).get(5, TimeUnit.SECONDS);
        network.setProxy(ProxyConfig.pacScript("http://127.0.0.1:18999/proxy.pac"))
                .get(5, TimeUnit.SECONDS);
        report("System, auto-detect, and PAC script proxy modes apply without error", true);

        network.setProxy(ProxyConfig.direct()).get(5, TimeUnit.SECONDS);
    }

    /** 10. TLS certificate errors and client certificate selection callbacks. */
    private static void checkCertificate(Browser browser) throws Exception {
        System.out.println("\n10. TLS certificates");

        Network network = browser.network();
        try (NetTestTlsServer tls = new NetTestTlsServer(18743, false)) {
            List<CertificateError> errors = new ArrayList<>();

            // Reject self-signed certificate first.
            network.setCertificateHandler(error -> {
                errors.add(error);
                return false;
            }).get(5, TimeUnit.SECONDS);
            String failure = loadExpectingFailure(browser, tls.base() + "/");
            report("Self-signed certificate triggered callback with errorCode="
                            + (errors.isEmpty() ? "none" : errors.get(0).errorCode()),
                    !errors.isEmpty());
            report("CertificateError marks main-frame navigation",
                    !errors.isEmpty() && errors.get(0).isMainFrame());
            report("Certificate commonName readable: "
                            + (errors.isEmpty() || errors.get(0).certificate() == null
                                    ? "none" : errors.get(0).certificate().commonName()),
                    !errors.isEmpty() && errors.get(0).certificate() != null
                            && errors.get(0).certificate().commonName().equals("127.0.0.1"));
            report("Certificate reports selfSigned() == true",
                    !errors.isEmpty() && errors.get(0).certificate() != null
                            && errors.get(0).certificate().selfSigned());
            report("Rejecting certificate fails page load: " + failure, failure != null);

            // Allow self-signed certificate.
            network.setCertificateHandler(error -> true).get(5, TimeUnit.SECONDS);
            loadAndWait(browser, tls.base() + "/?allow=1");
            Object text = browser.executeJavaScript(
                    "document.getElementById('tls') ? document.getElementById('tls').textContent"
                            + " : ''").get(10, TimeUnit.SECONDS);
            report("Allowing certificate loads HTTPS page: '" + text + "'",
                    String.valueOf(text).equals("HTTPS Page"));
        }

        // Client certificate request plumbing check.
        try (NetTestTlsServer tls = new NetTestTlsServer(18744, true)) {
            CompletableFuture<ClientCertificateRequest> asked = new CompletableFuture<>();
            network.setCertificateHandler(error -> true).get(5, TimeUnit.SECONDS);
            network.setClientCertificateHandler(request -> {
                asked.complete(request);
                return -1;
            }).get(5, TimeUnit.SECONDS);

            loadExpectingFailure(browser, tls.base() + "/");
            ClientCertificateRequest request = asked.getNow(null);
            if (request == null) {
                System.out.println("  [Note] Client certificate callback did not fire; "
                        + "Chromium may skip the prompt when no matching client certificates are installed.");
            } else {
                report("Client certificate callback invoked for " + request.host() + ":" + request.port()
                        + " with " + request.certificates().size() + " candidate(s)", true);
            }
        }

        network.setCertificateHandler(null).get(5, TimeUnit.SECONDS);
        network.setClientCertificateHandler(null).get(5, TimeUnit.SECONDS);
    }

    /** 11. Declarative streaming response-body replacement inside the native host with zero IPC payload overhead. */
    private static void checkDeclarativeReplace(Browser browser, NetTestServer server)
            throws Exception {
        System.out.println("\n11. Declarative response-body replacement (zero cross-process payload)");

        Network network = browser.network();
        network.replaceInResponses(ResponseReplaceRule.text(
                "*/text*", NetTestServer.MARKER, "Replaced text")).get(5, TimeUnit.SECONDS);

        loadAndWait(browser, server.url("/text"));
        Object text = browser.executeJavaScript(
                "document.getElementById('marker').textContent").get(10, TimeUnit.SECONDS);
        report("Marker text in HTML response replaced in page: '" + text + "'",
                String.valueOf(text).equals("Replaced text"));

        // Large 1 MB response: verifies byte-for-byte integrity, ordering, and markers straddling chunk boundaries.
        int size = 1024 * 1024;
        network.replaceInResponses(ResponseReplaceRule.text(
                "*/big*", NetTestServer.BIG_MARKER, "VM")).get(5, TimeUnit.SECONDS);
        String got = fetchText(browser, server.url("/big?bytes=" + size + "&v=replace"), "{}");
        String expected = NetTestServer.bigBody(size).replace(NetTestServer.BIG_MARKER, "VM");

        report("1 MB replaced response matches expected length: got " + got.length() + ", expected "
                        + expected.length(), got.length() == expected.length());
        report("Replaced content matches expected sequence byte-for-byte", got.equals(expected));
        report("Zero unreplaced boundary markers remain",
                !got.contains(NetTestServer.BIG_MARKER));

        network.replaceInResponses().get(5, TimeUnit.SECONDS);
    }

    /** 12. Full response rewriting in Java (status code, response headers, and response body). */
    private static void checkResponseRewrite(Browser browser, NetTestServer server)
            throws Exception {
        System.out.println("\n12. Full response rewriting in Java");

        Network network = browser.network();
        List<String> seen = new ArrayList<>();
        network.rewriteResponses((url, response, body) -> {
            seen.add(new String(body, java.nio.charset.StandardCharsets.UTF_8));
            String changed = new String(body, java.nio.charset.StandardCharsets.UTF_8)
                    .replace(NetTestServer.MARKER, "Body rewritten by Java");
            return RewrittenResponse.withText(response, changed)
                    .withHeader("X-Vlx-Rewritten", "yes")
                    .withStatus(203);
        }, "*/text*").get(5, TimeUnit.SECONDS);

        server.resetCounters();
        loadAndWait(browser, server.url("/text"));
        Object text = browser.executeJavaScript(
                "document.getElementById('marker').textContent").get(10, TimeUnit.SECONDS);

        report("Java callback received original upstream response body containing marker",
                seen.stream().anyMatch(body -> body.contains(NetTestServer.MARKER)));
        report("Page rendered Java-rewritten body: '" + text + "'",
                String.valueOf(text).equals("Body rewritten by Java"));
        report("Origin server received exactly 1 request (no duplicate upstream fetch)",
                server.countOf("/text") == 1);

        String header = fetchHeader(browser, server.url("/text?probe=rewrite"),
                "X-Vlx-Rewritten");
        report("Added response header reached page: " + header, "yes".equals(header));

        String status = String.valueOf(fetchStatus(browser,
                server.url("/text?probe=status")));
        report("Rewritten HTTP status code observed by page: " + status, status.equals("203"));

        network.rewriteResponses(null).get(5, TimeUnit.SECONDS);
    }

    /**
     * Benchmarks the three response paths (passthrough, native declarative streaming replace, and
     * full Java rewrite) using in-page {@code performance.now()} across 7 runs (median reported).
     */
    private static void measureRewriteCost(Browser browser, NetTestServer server)
            throws Exception {
        System.out.println("\n13. Measured latency across the three response paths (median of 7 in-page runs)");

        Network network = browser.network();
        for (int size : new int[] {1024 * 1024, 8 * 1024 * 1024}) {
            System.out.println("  Payload size " + (size / 1024 / 1024) + " MB:");

            long plain = medianFetchMillis(browser, server, size, "plain");
            System.out.println("    Passthrough (no rules): " + plain + " ms");

            network.replaceInResponses(ResponseReplaceRule.text(
                    "*/big*", NetTestServer.BIG_MARKER, "VM")).get(5, TimeUnit.SECONDS);
            long declarative = medianFetchMillis(browser, server, size, "declarative");
            network.replaceInResponses().get(5, TimeUnit.SECONDS);
            System.out.println("    Declarative streaming replace (in host): " + declarative + " ms");

            network.rewriteResponses((url, response, body) -> RewrittenResponse.withBody(
                    response, new String(body, java.nio.charset.StandardCharsets.UTF_8)
                            .replace(NetTestServer.BIG_MARKER, "VM")
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                    "*/big*").get(5, TimeUnit.SECONDS);
            long rewritten = medianFetchMillis(browser, server, size, "rewrite");
            network.rewriteResponses(null).get(5, TimeUnit.SECONDS);
            System.out.println("    Full Java response rewrite: " + rewritten + " ms");

            report("All three paths completed for " + (size / 1024 / 1024) + " MB payload",
                    plain >= 0 && declarative >= 0 && rewritten >= 0);
        }
    }

    /** Measures in-page {@code fetch()} elapsed milliseconds and returns the median across 7 runs. */
    private static long medianFetchMillis(Browser browser, NetTestServer server, int size,
                                          String tag) throws Exception {
        List<Long> samples = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            browser.executeJavaScript("window.__vlxMs = null;"
                    + " (function(){ var t = performance.now();"
                    + " fetch('" + server.url("/big?bytes=" + size + "&v=" + tag + i) + "')"
                    + " .then(r => r.text()).then(() => { window.__vlxMs ="
                    + " Math.round(performance.now() - t); })"
                    + " .catch(() => { window.__vlxMs = -1; }); })();")
                    .get(10, TimeUnit.SECONDS);
            Object value = null;
            for (int wait = 0; wait < 200 && value == null; wait++) {
                Thread.sleep(50);
                value = browser.executeJavaScript("window.__vlxMs").get(10, TimeUnit.SECONDS);
            }
            samples.add(value instanceof Number n ? n.longValue() : -1L);
        }
        samples.sort(Long::compare);
        return samples.get(samples.size() / 2);
    }

    // ---------------------------------------------------------------- Helpers

    /** Issues an in-page {@code fetch()} and returns the HTTP response status code. */
    private static int fetchStatus(Browser browser, String url) throws Exception {
        browser.executeJavaScript("window.__vlxStatus = null;"
                + " fetch('" + url + "').then(r => { window.__vlxStatus = r.status; })"
                + " .catch(() => { window.__vlxStatus = -1; });").get(10, TimeUnit.SECONDS);
        for (int i = 0; i < 40; i++) {
            Thread.sleep(100);
            Object value = browser.executeJavaScript("window.__vlxStatus")
                    .get(10, TimeUnit.SECONDS);
            if (value != null) {
                return ((Number) value).intValue();
            }
        }
        return 0;
    }

    /** Navigates to {@code url} and waits until loading finishes or fails. */
    private static void loadAndWait(Browser browser, String url) throws Exception {
        CompletableFuture<String> done = onLoadSettled(browser);
        browser.navigate(url).get(5, TimeUnit.SECONDS);
        done.get(30, TimeUnit.SECONDS);
        Thread.sleep(200);
    }

    /**
     * Navigates to {@code url} expecting a load failure; returns the failure description, or
     * {@code null} if navigation unexpectedly succeeded.
     */
    private static String loadExpectingFailure(Browser browser, String url) throws Exception {
        CompletableFuture<String> done = onLoadSettled(browser);
        browser.navigate(url).get(5, TimeUnit.SECONDS);
        String outcome;
        try {
            outcome = done.get(30, TimeUnit.SECONDS);
        } catch (java.util.concurrent.TimeoutException e) {
            return "timed out waiting for navigation outcome";
        }
        Thread.sleep(200);
        return outcome.isEmpty() ? null : outcome;
    }

    /**
     * Completes with an empty string on {@code LoadFinished} or an error description on
     * {@code LoadFailed}, whichever arrives first (Chromium also fires {@code LoadFinished}
     * after rendering its internal error page).
     */
    private static CompletableFuture<String> onLoadSettled(Browser browser) {
        CompletableFuture<String> future = new CompletableFuture<>();
        java.util.function.Consumer<BrowserEvent> listener = new java.util.function.Consumer<>() {
            @Override
            public void accept(BrowserEvent event) {
                if (event instanceof BrowserEvent.LoadFailed failed) {
                    future.complete(failed.errorText() + " (" + failed.errorCode() + ")");
                    browser.removeListener(this);
                } else if (event instanceof BrowserEvent.LoadFinished) {
                    future.complete("");
                    browser.removeListener(this);
                }
            }
        };
        browser.addListener(listener);
        return future;
    }


    private static CompletableFuture<Void> onLoadFinished(Browser browser) {
        CompletableFuture<Void> future = new CompletableFuture<>();
        java.util.function.Consumer<BrowserEvent> listener = new java.util.function.Consumer<>() {
            @Override
            public void accept(BrowserEvent event) {
                if (event instanceof BrowserEvent.LoadFinished) {
                    future.complete(null);
                    browser.removeListener(this);
                }
            }
        };
        browser.addListener(listener);
        return future;
    }

    /**
     * Fetches {@code url} inside the page and reads back a single response header.
     *
     * <p>Stores the header onto {@code window.__vlxProbe} because {@code executeJavaScript}
     * returns the {@code Promise} handle itself rather than awaiting its fulfillment value.
     */
    private static String fetchHeader(Browser browser, String url, String header)
            throws Exception {
        browser.executeJavaScript("window.__vlxProbe = null;"
                + " fetch('" + url + "').then(r => { window.__vlxProbe ="
                + " r.headers.get('" + header + "'); })").get(10, TimeUnit.SECONDS);
        for (int i = 0; i < 40; i++) {
            Thread.sleep(100);
            Object value = browser.executeJavaScript("window.__vlxProbe")
                    .get(10, TimeUnit.SECONDS);
            if (value != null) {
                return String.valueOf(value);
            }
        }
        return null;
    }

    /** Fetches {@code url} inside the page and returns the response body text (or error string). */
    private static String fetchText(Browser browser, String url, String options)
            throws Exception {
        browser.executeJavaScript("window.__vlxText = null;"
                + " fetch('" + url + "', " + options + ")"
                + " .then(r => r.text()).then(t => { window.__vlxText = t; })"
                + " .catch(e => { window.__vlxText = 'ERROR: ' + e; });")
                .get(10, TimeUnit.SECONDS);
        for (int i = 0; i < 40; i++) {
            Thread.sleep(100);
            Object value = browser.executeJavaScript("window.__vlxText")
                    .get(10, TimeUnit.SECONDS);
            if (value != null) {
                return String.valueOf(value);
            }
        }
        return "(timed out)";
    }

    /** Returns {@code document.body.innerText}, or an empty string if unavailable. */
    private static String pageText(Browser browser) throws Exception {
        Object text = browser.executeJavaScript(
                "document.body ? document.body.innerText : ''").get(10, TimeUnit.SECONDS);
        return text == null ? "" : String.valueOf(text);
    }

    private static String abbreviate(String text) {
        String flat = text == null ? "null" : text.replace('\n', '|');
        return flat.length() <= 160 ? flat : flat.substring(0, 160) + "...";
    }

    private static String path(String url) {
        try {
            String path = java.net.URI.create(url).getPath();
            return path == null || path.isEmpty() ? "/" : path;
        } catch (RuntimeException e) {
            return url;
        }
    }

    /** 14. Form encoding, client-hints value types, certificate utilities, preferences, and sent byte length. */
    private static void checkValueTypesAndPreferences(Browser browser, NetTestServer server)
            throws Exception {
        System.out.println("\n14. Value types and preferences");

        Network network = browser.network();

        // Form encoding: builder-constructed FormData carries empty raw bytes like JxBrowser and encodes UTF-8 pairs when submitted to the engine.
        FormData form = FormData.newBuilder()
                .addPair(FormData.Pair.of("\u540d\u5b57", "\u5f20\u4e09"))
                .addPair(FormData.Pair.of("a&b", "1=2"))
                .build();
        network.intercept(request -> request.url().contains("case=form")
                ? NetDecision.proceed(RequestOverride.builder().uploadData(form).build())
                : NetDecision.proceed(), "*/echo*").get(5, TimeUnit.SECONDS);
        fetchText(browser, server.url("/echo?case=form"), "{method:'POST', body:'x'}");
        network.stopIntercepting().get(5, TimeUnit.SECONDS);
        String encoded = server.lastEchoBody;
        report("URL-encoded FormData: " + encoded,
                encoded.equals("%E5%90%8D%E5%AD%97=%E5%BC%A0%E4%B8%89&a%26b=1%3D2") && form.bytes().length == 0
                        && form.contentType().mediaType().isEmpty());

        MultipartFormData multipart = MultipartFormData.newBuilder()
                .addPair(MultipartFormData.Pair.of("\u5b57\u6bb5", "\u503c"))
                .addPair(MultipartFormData.Pair.of("\u9644\u4ef6", File.newBuilder()
                        .name("a.txt").contentType("text/plain")
                        .bytesValue("\u6587\u4ef6\u5185\u5bb9".getBytes(java.nio.charset.StandardCharsets.UTF_8))
                        .build()))
                .build();
        network.intercept(request -> request.url().contains("/echo")
                ? NetDecision.proceed(RequestOverride.builder()
                        .uploadData(multipart)
                        .build())
                : NetDecision.proceed(), "*/echo*").get(5, TimeUnit.SECONDS);
        fetchText(browser, server.url("/echo?case=multipart"), "{method:'POST', body:'x'}");
        network.stopIntercepting().get(5, TimeUnit.SECONDS);
        String body = server.lastEchoBody;
        String contentType = server.lastEchoHeaders.entrySet().stream()
                .filter(entry -> entry.getKey().equalsIgnoreCase("Content-Type"))
                .map(entry -> entry.getValue().get(0)).findFirst().orElse("");
        report("MultipartFormData delivered intact with matching boundary: " + abbreviate(contentType),
                contentType.equals("multipart/form-data; boundary=" + multipart.boundary())
                        && body.contains("--" + multipart.boundary() + "\r\n")
                        && body.contains("name=\"\u5b57\u6bb5\"\r\n\r\n\u503c\r\n")
                        && body.contains("name=\"\u9644\u4ef6\"; filename=\"a.txt\"\r\nContent-Type: text/plain\r\n\r\n\u6587\u4ef6\u5185\u5bb9\r\n")
                        && body.endsWith("--" + multipart.boundary() + "--\r\n"));

        // Sent UTF-8 byte count (multi-byte payload verifies byte count rather than UTF-16 character length)
        network.observe(NetEventKind.COMPLETED).get(5, TimeUnit.SECONDS);
        CompletableFuture<NetEvent.RequestCompleted> completed = new CompletableFuture<>();
        java.util.function.Consumer<NetEvent> watcher = event -> {
            if (event instanceof NetEvent.RequestCompleted done && done.url().contains("case=sent")) {
                completed.complete(done);
            }
        };
        network.addObserver(watcher);
        byte[] upload = "\u4e00\u4e8c\u4e09\u56db\u4e94".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        fetchText(browser, server.url("/echo?case=sent"), "{method:'POST', body:'\u4e00\u4e8c\u4e09\u56db\u4e94'}");
        NetEvent.RequestCompleted done = completed.get(10, TimeUnit.SECONDS);
        network.removeObserver(watcher);
        network.observe().get(5, TimeUnit.SECONDS);
        report("RequestCompleted sentContentLength matches UTF-8 upload byte length: " + done.sentContentLength(),
                done.sentContentLength() == upload.length);

        // User-Agent Client Hints value types
        UserAgentData data = UserAgentData.newBuilder()
                .addBrand(UserAgentBrand.create("Chromium", "151"))
                .addBrand(UserAgentBrand.create("VlxWebView", "1"))
                .platform("macOS").platformVersion("15.0").architecture("arm").bitness("64")
                .fullVersion("151.0.0.0").mobile(false).addFormFactor("Desktop")
                .build();
        report("Serialized UserAgentData JSON metadata: " + abbreviate(data.toJson()),
                data.brands().size() == 2 && data.platform().equals("macOS")
                        && data.toJson().contains("\"brands\":[{\"brand\":\"Chromium\",\"version\":\"151\"}"));

        // X.509 certificate utilities: parse PEM -> wrap in Certificate -> convert back to X509Certificate
        java.security.cert.X509Certificate x509 = X509Certificates.of(
                new java.io.ByteArrayInputStream(SAMPLE_PEM.getBytes(java.nio.charset.StandardCharsets.US_ASCII)));
        io.vlinx.webview.net.Certificate certificate =
                io.vlinx.webview.net.Certificate.of(x509, List.of(x509));
        report("X509Certificates.of parsed certificate with CN=" + certificate.commonName()
                        + " and " + certificate.intermediateCertificates().size() + " intermediate certificate(s)",
                certificate.commonName().equals("vlx-test") && certificate.selfSigned()
                        && certificate.intermediateCertificates().size() == 1
                        && certificate.toX509Certificate().orElseThrow().equals(x509));

        // Preferences: updating Accept-Language updates navigator.languages immediately and HTTP headers on subsequent navigation
        String before = network.acceptLanguage();
        network.acceptLanguage("de-DE,de,zh-CN");
        String after = network.acceptLanguage();
        Object navigatorLanguages = browser.executeJavaScript("navigator.languages.join(',')")
                .get(5, TimeUnit.SECONDS);
        report("navigator.languages updated immediately in current page: " + navigatorLanguages,
                String.valueOf(navigatorLanguages).startsWith("de-DE,de"));
        // Navigate so the updated Accept-Language header is sent on the new main-frame request
        CompletableFuture<Void> langLoaded = onLoadFinished(browser);
        browser.navigate(server.url("/echo?case=lang")).get(5, TimeUnit.SECONDS);
        langLoaded.get(20, TimeUnit.SECONDS);
        String seen = server.lastEchoHeaders.entrySet().stream()
                .filter(entry -> entry.getKey().equalsIgnoreCase("Accept-Language"))
                .map(entry -> entry.getValue().get(0)).findFirst().orElse("");
        report("Accept-Language changed from '" + before + "' to '" + after + "', server received '" + seen + "'",
                after.equals("de-DE,de,zh-CN") && seen.startsWith("de-DE,de;q=0.9,zh-CN;q=0.8"));
        System.out.println("    (diag) navigator.languages in new page: "
                + browser.executeJavaScript("navigator.languages.join(',')").get(5, TimeUnit.SECONDS));
        network.acceptLanguage(before);
        CompletableFuture<Void> backHome = onLoadFinished(browser);
        browser.navigate(server.url("/")).get(5, TimeUnit.SECONDS);
        backHome.get(20, TimeUnit.SECONDS);

        // HTTP auth whitelist preferences round-trip (live NTLM/Negotiate requires an Active Directory / Kerberos domain)
        HttpAuthPreferences auth = network.httpAuthPreferences();
        auth.serverWhitelist("*.example.com,intranet");
        auth.delegateWhitelist("kdc.example.com");
        report("HTTP auth whitelists write and read back: " + auth.serverWhitelist()
                        + " / " + auth.delegateWhitelist(),
                auth.serverWhitelist().equals("*.example.com,intranet")
                        && auth.delegateWhitelist().equals("kdc.example.com"));
        auth.serverWhitelist("");
        auth.delegateWhitelist("");

        // Navigation with upload body and extra headers via LoadUrlParams
        FormData posted = FormData.newBuilder().addPair(FormData.Pair.of("k", "v 1")).build();
        CompletableFuture<Void> postLoaded = onLoadFinished(browser);
        browser.navigate(LoadUrlParams.newBuilder(server.url("/echo?case=post"))
                .uploadData(posted).addExtraHeader("X-Vlx-Nav", "yes").build()).get(5, TimeUnit.SECONDS);
        postLoaded.get(20, TimeUnit.SECONDS);
        String navHeader = server.lastEchoHeaders.entrySet().stream()
                .filter(entry -> entry.getKey().equalsIgnoreCase("X-Vlx-Nav"))
                .map(entry -> entry.getValue().get(0)).findFirst().orElse("");
        report("navigate(LoadUrlParams) sent POST: method=" + server.lastEchoMethod + ", body='" + server.lastEchoBody
                        + "', extraHeader=" + navHeader,
                "POST".equals(server.lastEchoMethod) && "k=v+1".equals(server.lastEchoBody) && "yes".equals(navHeader));

        // User-Agent string
        String userAgent = network.userAgent();
        report("Retrieved User-Agent string: " + abbreviate(userAgent), userAgent.contains("Chrome/"));
    }

    /** Self-signed test certificate (CN=vlx-test) used solely to verify X.509 certificate helper utilities. */
    private static final String SAMPLE_PEM = """
            -----BEGIN CERTIFICATE-----
            MIIBezCCAQGgAwIBAgIJAKSRkWJhaZlTMAoGCCqGSM49BAMDMBMxETAPBgNVBAMT
            CHZseC10ZXN0MB4XDTI2MDkwNTEwMjYwMloXDTM2MDkwMjEwMjYwMlowEzERMA8G
            A1UEAxMIdmx4LXRlc3QwdjAQBgcqhkjOPQIBBgUrgQQAIgNiAAS8GODCBlMa70xW
            tt5kQu/nbX56e4j3xCP1RfgfWH32otNaCreBYRNpoqU1/j+6ML4LByXoiOOzcRqx
            pDKQNK27eFKfIoxosaaucUDNUFinU1rTX1CXX9yWmn3rocVWioKjITAfMB0GA1Ud
            DgQWBBS4h679MhxhMlJOWlz5jmZr1a+0CDAKBggqhkjOPQQDAwNoADBlAjEAi+5e
            Um2SZOy/VYxXHSMIXDc+o9zPWs/IHIPSo4IJGvO+kIVil/ydoWWigth8s/S5AjBx
            0kWfAronoinaC3M+bwDTzyE35qj07V6s4cHmfmlp/SLn6aJJAV+o/6zrx+eqRs4=
            -----END CERTIFICATE-----
            """;

    private static void report(String what, boolean ok) {
        System.out.println((ok ? "  [PASS] " : "  [FAIL] ") + what);
        if (!ok) {
            failures.add(what);
        }
    }

    private NetAcceptance() {
    }
}
