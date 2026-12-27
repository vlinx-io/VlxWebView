package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.LoadUrlParams;
import io.vlinx.webview.navigation.Navigation;
import io.vlinx.webview.net.ByteData;
import io.vlinx.webview.net.ContentType;
import io.vlinx.webview.net.File;
import io.vlinx.webview.net.FormData;
import io.vlinx.webview.net.HttpHeader;
import io.vlinx.webview.net.HttpStatus;
import io.vlinx.webview.net.MultipartFormData;
import io.vlinx.webview.net.TextData;
import io.vlinx.webview.net.UserAgentBrand;
import io.vlinx.webview.net.UserAgentData;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/** Upload data value types, HttpStatus, UserAgentData, and LoadUrlParams POST navigations seen by a real server. */
public final class UploadDataAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static boolean throwsType(Class<? extends Throwable> type, Runnable action) {
        try { action.run(); return false; } catch (RuntimeException e) { return type.isInstance(e); }
    }

    private record Received(String method, String contentType, String body, String extra) { }

    public static void main(String[] args) throws Exception {
        // ContentType.
        ContentType.Builder ctb = ContentType.newBuilder("text/html");
        check("ContentType.Builder setters return it", ctb.charset("UTF-8") == ctb && ctb.boundary("xyz") == ctb);
        ContentType ct = ctb.build();
        check("ContentType getters", ct.mediaType().equals("text/html") && ct.charset().orElse("").equals("UTF-8")
                && ct.boundary().orElse("").equals("xyz"));
        check("ContentType without charset/boundary", ContentType.newBuilder("a/b").build().charset().isEmpty()
                && ContentType.newBuilder("a/b").build().boundary().isEmpty());
        check("ContentType blank media type / charset / boundary IAE", throwsType(IllegalArgumentException.class, () -> ContentType.newBuilder(" "))
                && throwsType(IllegalArgumentException.class, () -> ContentType.newBuilder("a/b").charset(" "))
                && throwsType(IllegalArgumentException.class, () -> ContentType.newBuilder("a/b").boundary("")));

        // ByteData / TextData.
        check("ByteData.of(String) is UTF-8", Arrays.equals(ByteData.of("é").bytes(), "é".getBytes(StandardCharsets.UTF_8)));
        byte[] raw = {1, 2, 3};
        ByteData bd = ByteData.of(raw);
        raw[0] = 9;
        // 9.5.0 (checked against the jar): an untyped ByteData has an empty content type
        check("ByteData.of(byte[]) copies; no type given -> empty content type", Arrays.equals(bd.bytes(), new byte[]{1, 2, 3})
                && bd.contentType().mediaType().isEmpty() && bd.contentType().charset().isEmpty() && bd.contentType().boundary().isEmpty());
        check("ByteData.of(String, ContentType)", ByteData.of("x", ct).contentType() == ct);
        check("ByteData.of(byte[], ContentType)", ByteData.of(new byte[]{5}, ct).contentType() == ct && ByteData.of(new byte[]{5}, ct).bytes()[0] == 5);
        TextData td = TextData.of("hello \u4e16\u754c");
        // 9.5.0 (checked against the jar): a hand-built TextData has empty bytes and an empty content type
        check("TextData.of / data; hand-built: empty bytes and content type", td.data().equals("hello \u4e16\u754c")
                && td.bytes().length == 0 && td.contentType().mediaType().isEmpty());

        // HttpStatus.
        check("HttpStatus.of known returns the constant", HttpStatus.of(404) == HttpStatus.NOT_FOUND && HttpStatus.of(301) == HttpStatus.MOVED_P);
        check("HttpStatus.value", HttpStatus.OK.value() == 200 && HttpStatus.of(299).value() == 299);
        check("HttpStatus.equals / hashCode by value", HttpStatus.of(299).equals(HttpStatus.of(299))
                && HttpStatus.of(299).hashCode() == HttpStatus.of(299).hashCode() && !HttpStatus.OK.equals(HttpStatus.CREATED));

        // FormData / MultipartFormData / File.
        FormData.Pair pair = FormData.Pair.of("k", "v");
        check("FormData.Pair.of / key / value", pair.key().equals("k") && pair.value().equals("v"));
        FormData.Builder fb = FormData.newBuilder();
        check("FormData.Builder.addPair returns it", fb.addPair(pair) == fb);
        FormData form = fb.addPair(FormData.Pair.of("\u540d\u5b57", "\u5f20 \u4e09")).build();
        check("FormData.data", form.data().size() == 2 && form.data().get(1).key().equals("\u540d\u5b57"));
        check("FormData built by hand: empty bytes and empty content type (as in 9.5.0)", form.bytes().length == 0
                && form.contentType().mediaType().isEmpty());
        Path tmp = Files.createDirectories(Path.of(System.getProperty("user.home"), "Temp", "vlx-webview-upload"));
        Path onDisk = Files.writeString(tmp.resolve("disk.txt"), "from disk");
        File.Builder fileBuilder = File.newBuilder();
        check("File.Builder setters return it", fileBuilder.name("a.txt") == fileBuilder && fileBuilder.contentType("text/plain") == fileBuilder
                && fileBuilder.bytesValue("inline".getBytes(StandardCharsets.UTF_8)) == fileBuilder);
        File inline = fileBuilder.build();
        File disk = File.newBuilder().name("disk.txt").contentType("text/plain").pathValue(onDisk).build();
        check("File getters", inline.name().equals("a.txt") && inline.contentType().equals("text/plain")
                && inline.bytesValue().isPresent() && inline.pathValue().isEmpty()
                && disk.pathValue().orElse("").equals(onDisk.toString()) && disk.bytesValue().isEmpty());
        MultipartFormData.Pair sp = MultipartFormData.Pair.of("field", "value"), fp = MultipartFormData.Pair.of("file", inline);
        check("MultipartFormData.Pair.of(String) / of(File) / key / stringValue / fileValue", sp.key().equals("field")
                && sp.stringValue().orElse("").equals("value") && sp.fileValue().isEmpty()
                && fp.fileValue().orElse(null) == inline && fp.stringValue().isEmpty());
        MultipartFormData.Builder mb = MultipartFormData.newBuilder();
        check("MultipartFormData.Builder.addPair returns it", mb.addPair(sp) == mb);
        MultipartFormData multipart = mb.addPair(fp).addPair(MultipartFormData.Pair.of("disk", disk)).build();
        check("MultipartFormData.data; built by hand: empty bytes and content type (as in 9.5.0); boundary()", multipart.data().size() == 3
                && multipart.bytes().length == 0 && multipart.contentType().mediaType().isEmpty() && !multipart.boundary().isEmpty());

        // UserAgentBrand / UserAgentData.
        UserAgentBrand brand = UserAgentBrand.create("Vlx", "9");
        check("UserAgentBrand.create / name / version", brand.name().equals("Vlx") && brand.version().equals("9"));
        UserAgentData.Builder ub = UserAgentData.newBuilder();
        check("UserAgentData.Builder setters return it", ub.addBrand(brand) == ub && ub.addFormFactor("Desktop") == ub && ub.fullVersion("9.1") == ub
                && ub.platform("macOS") == ub && ub.platformVersion("15") == ub && ub.architecture("arm") == ub && ub.bitness("64") == ub
                && ub.model("M") == ub && ub.mobile(true) == ub && ub.wow64(true) == ub);
        UserAgentData uad = ub.build();
        check("UserAgentData getters", uad.brands().equals(List.of(brand)) && uad.formFactors().equals(List.of("Desktop"))
                && uad.fullVersion().equals("9.1") && uad.platform().equals("macOS") && uad.platformVersion().equals("15")
                && uad.architecture().equals("arm") && uad.bitness().equals("64") && uad.model().equals("M") && uad.isMobile() && uad.isWow64());

        // LoadUrlParams getters.
        HttpHeader extra = HttpHeader.of("X-Extra", "1");
        LoadUrlParams lp = LoadUrlParams.newBuilder("http://example.com/").uploadData(td).addExtraHeader(extra).build();
        check("LoadUrlParams.url / uploadData / extraHeaders", lp.url().equals("http://example.com/") && lp.uploadData().orElse(null) == td
                && lp.extraHeaders().equals(List.of(extra)));

        // Real server.
        AtomicReference<Received> last = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] body = exchange.getRequestBody().readAllBytes();
            // The browser fetches /favicon.ico in the background after each load; it must not overwrite the request under test.
            if (!exchange.getRequestURI().getPath().equals("/favicon.ico")) last.set(new Received(exchange.getRequestMethod(), String.valueOf(exchange.getRequestHeaders().getFirst("Content-Type")),
                    new String(body, StandardCharsets.UTF_8), String.valueOf(exchange.getRequestHeaders().getFirst("X-Extra"))));
            byte[] page = "<!doctype html><p>ok".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html");
            exchange.sendResponseHeaders(200, page.length);
            exchange.getResponseBody().write(page);
            exchange.close();
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        Browser browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(400, 300).build());
        Navigation nav = browser.navigation();
        try {
            nav.loadUrlAndWait(base + "/start");
            nav.loadUrlAndWait(LoadUrlParams.newBuilder(base + "/bytes").uploadData(ByteData.of("raw bytes")).addExtraHeader(extra).build());
            Received r = last.get();
            check("uploadData(ByteData): POST, application/octet-stream, extra header sent", r.method().equals("POST")
                    && r.contentType().equals("application/octet-stream") && r.body().equals("raw bytes") && r.extra().equals("1"));
            nav.loadUrlAndWait(LoadUrlParams.newBuilder(base + "/bytes2").uploadData(ByteData.of("{}"))
                    .addExtraHeader(HttpHeader.of("Content-Type", "application/json")).build());
            check("ByteData: an extra Content-Type header overrides", last.get().contentType().equals("application/json"));
            nav.loadUrlAndWait(LoadUrlParams.newBuilder(base + "/text").uploadData(TextData.of("plain \u6587\u672c"))
                    .addExtraHeader(HttpHeader.of("Content-Type", "application/json")).build());
            r = last.get();
            System.out.println("OBSERVED text " + r);
            check("uploadData(TextData): text/plain wins over the extra Content-Type", r.contentType().startsWith("text/plain") && r.body().equals("plain \u6587\u672c"));
            nav.loadUrlAndWait(LoadUrlParams.newBuilder(base + "/form").uploadData(form).build());
            r = last.get();
            check("uploadData(FormData): urlencoded body", r.contentType().startsWith("application/x-www-form-urlencoded")
                    && r.body().equals("k=v&%E5%90%8D%E5%AD%97=%E5%BC%A0+%E4%B8%89"));
            nav.loadUrlAndWait(LoadUrlParams.newBuilder(base + "/multi").uploadData(multipart).build());
            r = last.get();
            String boundary = multipart.boundary();
            System.out.println("OBSERVED multipart type " + r.contentType());
            check("uploadData(MultipartFormData): boundary, string, inline and on-disk files", r.contentType().equals("multipart/form-data; boundary=" + boundary)
                    && r.body().contains("name=\"field\"\r\n\r\nvalue\r\n")
                    && r.body().contains("filename=\"a.txt\"\r\nContent-Type: text/plain\r\n\r\ninline\r\n")
                    && r.body().contains("filename=\"disk.txt\"\r\nContent-Type: text/plain\r\n\r\nfrom disk\r\n")
                    && r.body().endsWith("--" + boundary + "--\r\n"));
        } finally {
            browser.close();
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
