package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.net.ByteData;
import io.vlinx.webview.net.ContentType;
import io.vlinx.webview.net.FormData;
import io.vlinx.webview.net.MultipartFormData;
import io.vlinx.webview.net.NetEvent;
import io.vlinx.webview.net.Network;
import io.vlinx.webview.net.TextData;
import io.vlinx.webview.net.UploadData;
import io.vlinx.webview.net.callback.BeforeSendUploadDataCallback;
import io.vlinx.webview.net.event.ResponseBytesReceived;
import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/** ResponseBytesReceived and BeforeSendUploadDataCallback against a local server that records what it receives. */
public final class UploadBytesCallbacksAcceptance {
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

    private static boolean waitFor(java.util.function.BooleanSupplier condition, int millis) throws InterruptedException {
        for (int i = 0; i < millis / 50; i++) {
            if (condition.getAsBoolean()) return true;
            Thread.sleep(50);
        }
        return condition.getAsBoolean();
    }

    private static String fetch(String url, String init) throws Exception {
        Object value = browser.mainFrame().orElseThrow().executeJavaScriptAsync("fetch('" + url + "'" + (init == null ? "" : ", " + init)
                + ").then(r => r.text()).catch(e => 'failed')").get(15, TimeUnit.SECONDS);
        if (value instanceof io.vlinx.webview.js.JsPromise promise) {
            CompletableFuture<Object> done = new CompletableFuture<>();
            promise.then(values -> done.complete(values.length > 0 ? values[0] : null),
                    values -> done.complete(values.length > 0 ? values[0] : null));
            return String.valueOf(done.get(15, TimeUnit.SECONDS));
        }
        return String.valueOf(value);
    }

    record Received(String contentType, String body) { }

    public static void main(String[] args) throws Exception {
        check("Response.override(null) -> NPE", throwsType(NullPointerException.class, () -> BeforeSendUploadDataCallback.Response.override((TextData) null)));

        Map<String, Received> received = new ConcurrentHashMap<>();
        StringBuilder big = new StringBuilder("<!doctype html><title>big</title><pre>");
        for (int i = 0; i < 6000; i++) big.append("line ").append(i).append(" of the large response body\n");
        big.append("</pre>");
        byte[] bigBody = big.toString().getBytes(StandardCharsets.UTF_8);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            byte[] in = exchange.getRequestBody().readAllBytes();
            received.put(path, new Received(String.valueOf(exchange.getRequestHeaders().getFirst("Content-Type")), new String(in, StandardCharsets.UTF_8)));
            byte[] body = path.equals("/big") ? bigBody : ("ok " + path).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(400, 300).build());
        Network network = browser.network();
        try {
            browser.navigation().loadUrlAndWait(base + "/start");

            // ResponseBytesReceived
            List<ResponseBytesReceived> chunks = new CopyOnWriteArrayList<>();
            network.on(ResponseBytesReceived.class, chunks::add);
            List<NetEvent> legacy = new CopyOnWriteArrayList<>();
            network.addObserver(legacy::add);
            Thread.sleep(300);
            browser.navigation().loadUrlAndWait(base + "/big");
            Thread.sleep(500);
            List<ResponseBytesReceived> page = chunks.stream().filter(c -> c.urlRequest().url().equals(base + "/big")).toList();
            ByteArrayOutputStream joined = new ByteArrayOutputStream();
            for (ResponseBytesReceived c : page) joined.write(c.data());
            System.out.println("OBSERVED " + page.size() + " chunks, " + joined.size() + " bytes of " + bigBody.length
                    + ", mime=" + (page.isEmpty() ? "-" : page.get(0).mimeType() + " charset=" + page.get(0).charset()));
            check("ResponseBytesReceived: the chunks add up to the body the server sent", page.size() > 1
                    && java.util.Arrays.equals(joined.toByteArray(), bigBody));
            ResponseBytesReceived first = page.get(0);
            check("ResponseBytesReceived.network / urlRequest", first.network() == network && first.urlRequest().method().equals("GET"));
            check("ResponseBytesReceived.mimeType / charset", first.mimeType().map(Object::toString).orElse("").equals("text/html")
                    && first.charset().orElse("").equalsIgnoreCase("utf-8"));
            byte[] copy = first.data();
            copy[0] ^= 1;
            check("ResponseBytesReceived.data returns a copy", first.data()[0] != copy[0]);
            check("legacy observers get no body chunks they did not ask for", legacy.stream().noneMatch(e -> e instanceof NetEvent.ResponseBytes));

            // BeforeSendUploadDataCallback
            List<BeforeSendUploadDataCallback.Params> asked = new CopyOnWriteArrayList<>();
            network.set(BeforeSendUploadDataCallback.class, params -> {
                asked.add(params);
                String url = params.urlRequest().url();
                if (url.endsWith("/text")) return BeforeSendUploadDataCallback.Response.override(TextData.of("replaced text"));
                if (url.endsWith("/form")) return BeforeSendUploadDataCallback.Response.override(FormData.newBuilder()
                        .addPair(FormData.Pair.of("a", "1")).addPair(FormData.Pair.of("b", "x y")).build());
                if (url.endsWith("/bytes")) return BeforeSendUploadDataCallback.Response.override(ByteData.of(new byte[]{1, 2, 3},
                        ContentType.newBuilder("application/octet-stream").build()));
                if (url.endsWith("/multi")) return BeforeSendUploadDataCallback.Response.override(MultipartFormData.newBuilder()
                        .addPair(MultipartFormData.Pair.of("field", "value")).build());
                if (url.endsWith("/throws")) throw new IllegalStateException("boom");
                return BeforeSendUploadDataCallback.Response.proceed();
            });
            String form = "{method:'POST', headers:{'Content-Type':'application/x-www-form-urlencoded'}, body:'k=v&name=J%20S'}";
            fetch(base + "/plain", form);
            BeforeSendUploadDataCallback.Params p = asked.stream().filter(x -> x.urlRequest().url().endsWith("/plain")).findFirst().orElse(null);
            System.out.println("OBSERVED params uploadData=" + (p == null ? "-" : p.uploadData().getClass().getSimpleName() + " " + new String(p.uploadData().bytes())));
            check("Params.urlRequest", p != null && p.urlRequest().method().equals("POST"));
            check("Params.uploadData: a urlencoded body comes back as FormData with its pairs", p.uploadData() instanceof FormData f
                    && f.data().equals(List.of(FormData.Pair.of("k", "v"), FormData.Pair.of("name", "J S"))));
            check("UploadData from a request: bytes() are the request body, contentType() is parsed from its header",
                    new String(p.uploadData().bytes(), StandardCharsets.UTF_8).equals("k=v&name=J%20S")
                            && p.uploadData().contentType().mediaType().equals("application/x-www-form-urlencoded"));
            check("Params.httpHeaders has the page's Content-Type", p.httpHeaders().stream()
                    .anyMatch(h -> h.name().equalsIgnoreCase("Content-Type") && h.value().startsWith("application/x-www-form-urlencoded")));
            check("Response.proceed sends the body unchanged", received.get("/plain").body().equals("k=v&name=J%20S"));

            fetch(base + "/text", form);
            System.out.println("OBSERVED /text " + received.get("/text"));
            check("Response.override(TextData): body and Content-Type replaced", received.get("/text").body().equals("replaced text")
                    && received.get("/text").contentType().startsWith("text/plain"));
            fetch(base + "/form", "{method:'POST', body:'old'}");
            System.out.println("OBSERVED /form " + received.get("/form"));
            check("Response.override(FormData)", received.get("/form").body().equals("a=1&b=x+y")
                    && received.get("/form").contentType().startsWith("application/x-www-form-urlencoded"));
            fetch(base + "/bytes", "{method:'POST', body:'old'}");
            check("Response.override(ByteData)", received.get("/bytes").body().equals("\u0001\u0002\u0003")
                    && received.get("/bytes").contentType().startsWith("application/octet-stream"));
            fetch(base + "/multi", "{method:'POST', body:'old'}");
            System.out.println("OBSERVED /multi " + received.get("/multi").contentType());
            check("Response.override(MultipartFormData)", received.get("/multi").contentType().startsWith("multipart/form-data; boundary=")
                    && received.get("/multi").body().contains("name=\"field\"") && received.get("/multi").body().contains("value"));
            fetch(base + "/throws", "{method:'POST', body:'kept'}");
            check("callback throwing -> proceed", received.get("/throws").body().equals("kept"));
            asked.clear();
            fetch(base + "/get", null);
            check("requests without a body are not asked", received.containsKey("/get") && asked.isEmpty());
            BeforeSendUploadDataCallback.Params textParams;
            fetch(base + "/plaintext", "{method:'POST', headers:{'Content-Type':'text/plain'}, body:'hello'}");
            textParams = asked.stream().filter(x -> x.urlRequest().url().endsWith("/plaintext")).findFirst().orElse(null);
            check("Params.uploadData: text/plain comes back as TextData with its bytes and type", textParams != null
                    && textParams.uploadData() instanceof TextData t && t.data().equals("hello")
                    && new String(t.bytes(), StandardCharsets.UTF_8).equals("hello") && t.contentType().mediaType().equals("text/plain"));
            fetch(base + "/json", "{method:'POST', headers:{'Content-Type':'application/json; charset=utf-8'}, body:'{\"a\":1}'}");
            BeforeSendUploadDataCallback.Params jsonParams = asked.stream().filter(x -> x.urlRequest().url().endsWith("/json")).findFirst().orElse(null);
            System.out.println("OBSERVED /json " + (jsonParams == null ? "-" : jsonParams.uploadData().getClass().getSimpleName() + " "
                    + jsonParams.uploadData().contentType() + " " + new String(jsonParams.uploadData().bytes(), StandardCharsets.UTF_8)));
            check("other types come back as ByteData: request bytes, media type and charset", jsonParams != null
                    && jsonParams.uploadData() instanceof ByteData b && new String(b.bytes(), StandardCharsets.UTF_8).equals("{\"a\":1}")
                    && b.contentType().mediaType().equals("application/json") && b.contentType().charset().orElse("").equals("utf-8")
                    && received.get("/json").body().equals("{\"a\":1}"));
            network.remove(BeforeSendUploadDataCallback.class);
            asked.clear();
            fetch(base + "/after", "{method:'POST', body:'free'}");
            check("after remove: not asked", asked.isEmpty() && received.get("/after").body().equals("free"));
        } finally {
            browser.close();
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
