package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.EngineOptions;
import io.vlinx.webview.ObjectClosedException;
import io.vlinx.webview.net.HttpHeader;
import io.vlinx.webview.net.HttpStatus;
import io.vlinx.webview.net.Scheme;
import io.vlinx.webview.net.TextData;
import io.vlinx.webview.net.UrlRequestJob;
import io.vlinx.webview.net.callback.InterceptUrlRequestCallback;
import io.vlinx.webview.net.callback.InterceptUrlRequestCallback.Response;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * EngineOptions.addScheme + InterceptUrlRequestCallback + UrlRequestJob on a real page: a custom scheme and plain http,
 * streamed bodies (the second chunk is only written after the page has read the first), headers, status, fail(),
 * proceed(), and a body larger than one control message.
 */
public final class UrlRequestJobAcceptance {
    private static int checks;
    private static Browser browser;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static boolean throwsType(Class<? extends Throwable> type, Runnable action) {
        try { action.run(); return false; } catch (RuntimeException e) { return type.isInstance(e); }
    }

    private static String js(String script) {
        Object value = browser.mainFrame().orElseThrow().executeJavaScript(script);
        return String.valueOf(value);
    }

    /** Run an async page script that stores its result in window.out, then wait for it. */
    private static String await(String asyncBody) throws Exception {
        js("window.out = undefined; (async () => { try { window.out = String(await (async () => {" + asyncBody
                + "})()); } catch (e) { window.out = 'error:' + e.name; } })(); 0");
        for (int i = 0; i < 300; i++) {
            String out = js("String(window.out)");
            if (!out.equals("undefined")) return out;
            Thread.sleep(50);
        }
        return "timeout";
    }

    private static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    public static void main(String[] args) throws Exception {
        Scheme app = Scheme.of("VlxJob");
        check("Scheme.of lowercases; name(); equality by name", app.name().equals("vlxjob") && app.equals(Scheme.of("vlxjob"))
                && Scheme.HTTPS.name().equals("https"));
        check("Scheme.of rejects null and invalid names", throwsType(NullPointerException.class, () -> Scheme.of(null))
                && throwsType(IllegalArgumentException.class, () -> Scheme.of("")) && throwsType(IllegalArgumentException.class, () -> Scheme.of("1ab")));

        UrlRequestJob.Options options = UrlRequestJob.Options.newBuilder(HttpStatus.CREATED)
                .addHttpHeader(HttpHeader.of("X-Multi", "a")).addHttpHeader(HttpHeader.of("X-Multi", "b")).build();
        check("Options: httpStatus and headers in order with duplicates", options.httpStatus().equals(HttpStatus.CREATED)
                && options.httpHeaders().stream().map(h -> h.name() + "=" + h.value()).toList().equals(List.of("X-Multi=a", "X-Multi=b")));
        check("Options: headers are immutable; null arguments -> NPE",
                throwsType(UnsupportedOperationException.class, () -> options.httpHeaders().add(HttpHeader.of("a", "b")))
                        && throwsType(NullPointerException.class, () -> UrlRequestJob.Options.newBuilder(null))
                        && throwsType(NullPointerException.class, () -> UrlRequestJob.Options.newBuilder(HttpStatus.OK).addHttpHeader(null)));
        check("Response.intercept(null) -> NPE; proceed() has no job", throwsType(NullPointerException.class, () -> Response.intercept(null))
                && Response.proceed().job().isEmpty());

        Map<String, String> seenHeader = new ConcurrentHashMap<>();
        List<String> seen = new CopyOnWriteArrayList<>();
        List<UrlRequestJob> jobs = new CopyOnWriteArrayList<>();
        CountDownLatch firstChunkRead = new CountDownLatch(1);
        Map<String, Boolean> closedChecks = new ConcurrentHashMap<>();
        InterceptUrlRequestCallback custom = params -> {
            String url = params.urlRequest().url();
            String path = java.net.URI.create(url).getPath();
            seen.add(params.urlRequest().method() + " " + path);
            params.httpHeaders().stream().filter(h -> h.name().equalsIgnoreCase("X-Req")).findFirst()
                    .ifPresent(h -> seenHeader.put(path, h.value()));
            params.uploadData().ifPresent(data -> seenHeader.put(path + "#body", data instanceof TextData text ? "text:" + text.data() : data.getClass().getSimpleName()));
            switch (path) {
                case "/page": {
                    UrlRequestJob job = params.newUrlRequestJob(UrlRequestJob.Options.newBuilder(HttpStatus.OK)
                            .addHttpHeader(HttpHeader.of("Content-Type", "text/html; charset=utf-8")).build());
                    job.write(utf8("<!doctype html><title>job page</title><p id=a>\u7b2c\u4e00\u6bb5</p>"));
                    job.write(utf8("<p id=b>second</p>"));
                    job.complete();
                    jobs.add(job);
                    return Response.intercept(job);
                }
                case "/first-read":
                    firstChunkRead.countDown();
                    return Response.proceed();
                case "/stream": {
                    UrlRequestJob job = params.newUrlRequestJob(UrlRequestJob.Options.newBuilder(HttpStatus.OK)
                            .addHttpHeader(HttpHeader.of("Content-Type", "text/plain")).build());
                    jobs.add(job);
                    Thread writer = new Thread(() -> {
                        job.write(utf8("one|"));
                        try {
                            closedChecks.put("waited", firstChunkRead.await(15, TimeUnit.SECONDS));
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                        job.write(utf8("two"));
                        job.complete();
                        closedChecks.put("writeAfterComplete", throwsType(ObjectClosedException.class, () -> job.write(utf8("x"))));
                        closedChecks.put("completeTwice", throwsType(ObjectClosedException.class, job::complete));
                        closedChecks.put("failAfterComplete", throwsType(ObjectClosedException.class, job::fail));
                    }, "job-writer");
                    writer.start();
                    return Response.intercept(job);
                }
                case "/headers": {
                    UrlRequestJob job = params.newUrlRequestJob(UrlRequestJob.Options.newBuilder(HttpStatus.NOT_FOUND)
                            .addHttpHeader(HttpHeader.of("Content-Type", "text/plain"))
                            .addHttpHeader(HttpHeader.of("X-Multi", "a")).addHttpHeader(HttpHeader.of("X-Multi", "b")).build());
                    job.write(utf8("missing but with a body"));
                    job.complete();
                    return Response.intercept(job);
                }
                case "/fail": {
                    UrlRequestJob job = params.newUrlRequestJob(UrlRequestJob.Options.newBuilder(HttpStatus.OK)
                            .addHttpHeader(HttpHeader.of("Content-Type", "text/plain")).build());
                    job.write(utf8("partial"));
                    job.fail();
                    return Response.intercept(job);
                }
                case "/echo": {
                    UrlRequestJob job = params.newUrlRequestJob(UrlRequestJob.Options.newBuilder(HttpStatus.OK)
                            .addHttpHeader(HttpHeader.of("Content-Type", "text/plain")).build());
                    job.write(utf8("ok"));
                    job.complete();
                    return Response.intercept(job);
                }
                case "/throws":
                    throw new IllegalStateException("callback failure");
                case "/null-job":
                    closedChecks.put("newJobNull", throwsType(NullPointerException.class, () -> params.newUrlRequestJob(null)));
                    return Response.proceed();
                default:
                    return Response.proceed();
            }
        };

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        List<String> served = new CopyOnWriteArrayList<>();
        server.createContext("/", exchange -> {
            served.add(exchange.getRequestURI().getPath());
            byte[] bytes = utf8("<!doctype html><p id=server>from server</p>");
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        int big = 20 * 1024 * 1024;
        InterceptUrlRequestCallback http = params -> {
            String path = java.net.URI.create(params.urlRequest().url()).getPath();
            if (path.equals("/intercepted")) {
                UrlRequestJob job = params.newUrlRequestJob(UrlRequestJob.Options.newBuilder(HttpStatus.OK)
                        .addHttpHeader(HttpHeader.of("Content-Type", "text/html; charset=utf-8")).build());
                job.write(utf8("<!doctype html><p id=job>from job</p>"));
                job.complete();
                return Response.intercept(job);
            }
            if (path.equals("/big")) {
                UrlRequestJob job = params.newUrlRequestJob(UrlRequestJob.Options.newBuilder(HttpStatus.OK)
                        .addHttpHeader(HttpHeader.of("Content-Type", "application/octet-stream")).build());
                new Thread(() -> {
                    byte[] chunk = new byte[1024 * 1024];
                    java.util.Arrays.fill(chunk, (byte) 7);
                    for (int i = 0; i < big / chunk.length; i++) job.write(chunk);
                    job.complete();
                }, "big-writer").start();
                return Response.intercept(job);
            }
            return Response.proceed();
        };

        EngineOptions.Builder engine = EngineOptions.builder();
        check("addScheme refuses schemes the engine owns", throwsType(IllegalArgumentException.class, () -> engine.addScheme(Scheme.DATA, custom))
                && throwsType(IllegalArgumentException.class, () -> engine.addScheme(Scheme.FILE, custom))
                && throwsType(NullPointerException.class, () -> engine.addScheme(app, null)));
        EngineOptions engineOptions = engine.addScheme(app, custom).addScheme(Scheme.HTTP, http).build();
        check("EngineOptions.schemes() reads back in order", engineOptions.schemes().keySet().stream().map(Scheme::name).toList()
                .equals(List.of("vlxjob", "http")) && engineOptions.schemes().get(Scheme.of("vlxjob")) == custom);

        browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .engine(engineOptions)
                .url("about:blank").size(600, 400).build());
        try {
            browser.navigation().loadUrlAndWait("vlxjob://site/page");
            check("custom scheme page served by a job, UTF-8 from the Content-Type header",
                    js("document.title + '|' + document.getElementById('a').textContent + '|' + document.getElementById('b').textContent")
                            .equals("job page|\u7b2c\u4e00\u6bb5|second"));
            check("Params.urlRequest(): url and method", seen.contains("GET /page"));

            String streamed = await("const r = await fetch('vlxjob://site/stream'); const reader = r.body.getReader(); let text = '';"
                    + "const first = await reader.read(); text += new TextDecoder().decode(first.value);"
                    + "await fetch('vlxjob://site/first-read').catch(() => 0);"
                    + "for (;;) { const c = await reader.read(); if (c.done) break; text += new TextDecoder().decode(c.value); } return text;");
            System.out.println("OBSERVED stream '" + streamed + "' " + closedChecks);
            check("write() streams: the page read the first chunk before the second was written", streamed.equals("one|two")
                    && Boolean.TRUE.equals(closedChecks.get("waited")));
            check("after complete(): write/complete/fail throw ObjectClosedException", Boolean.TRUE.equals(closedChecks.get("writeAfterComplete"))
                    && Boolean.TRUE.equals(closedChecks.get("completeTwice")) && Boolean.TRUE.equals(closedChecks.get("failAfterComplete")));

            String headers = await("const r = await fetch('vlxjob://site/headers'); return r.status + '|' + r.headers.get('X-Multi') + '|' + await r.text();");
            System.out.println("OBSERVED headers " + headers);
            check("Options: status and repeated headers reach the page", headers.equals("404|a, b|missing but with a body"));

            String failed = await("const r = await fetch('vlxjob://site/fail'); return await r.text();");
            System.out.println("OBSERVED fail " + failed);
            check("fail(): the page sees a network error", failed.startsWith("error:"));

            String echo = await("const r = await fetch('vlxjob://site/echo', {method: 'POST', headers: {'X-Req': 'yes', 'Content-Type': 'text/plain'}, body: 'hello'});"
                    + " return await r.text();");
            System.out.println("OBSERVED echo " + echo + " " + seenHeader);
            check("Params.httpHeaders() and uploadData() carry the request", echo.equals("ok") && "yes".equals(seenHeader.get("/echo"))
                    && "text:hello".equals(seenHeader.get("/echo#body")) && seen.contains("POST /echo"));

            String proceeded = await("const r = await fetch('vlxjob://site/elsewhere'); return r.status;");
            String thrown = await("const r = await fetch('vlxjob://site/throws'); return r.status;");
            await("const r = await fetch('vlxjob://site/null-job'); return r.status;");
            check("custom scheme proceed(), and a throwing callback, give 404", proceeded.equals("404") && thrown.equals("404"));
            check("newUrlRequestJob(null) -> NPE", Boolean.TRUE.equals(closedChecks.get("newJobNull")));

            check("job ids are distinct UUIDs", jobs.size() == 2 && !jobs.get(0).id().equals(jobs.get(1).id())
                    && jobs.stream().allMatch(j -> java.util.UUID.fromString(j.id().uuid()).toString().equals(j.id().uuid())));

            browser.navigation().loadUrlAndWait(base + "/plain");
            check("http proceed(): the server answers", js("document.getElementById('server').textContent").equals("from server")
                    && served.contains("/plain"));
            browser.navigation().loadUrlAndWait(base + "/intercepted");
            check("http intercept(job): the job answers and the server never sees the request",
                    js("document.getElementById('job').textContent").equals("from job") && !served.contains("/intercepted"));

            String size = await("const r = await fetch('" + base + "/big'); const b = await r.arrayBuffer(); const v = new Uint8Array(b);"
                    + " return b.byteLength + '|' + v[0] + '|' + v[b.byteLength - 1];");
            System.out.println("OBSERVED big " + size);
            check("a 20 MB body in 1 MB writes arrives whole (more than one control message holds)", size.equals(big + "|7|7")
                    && !served.contains("/big"));
            check("only the http callback saw http requests; other schemes untouched", !seen.contains("GET /plain")
                    && Set.of("/plain", "/favicon.ico").containsAll(served));
        } finally {
            browser.close();
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
