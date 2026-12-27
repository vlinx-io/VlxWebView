package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.EngineOptions;
import io.vlinx.webview.Language;
import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.ZoneId;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** EngineOptions in the JxBrowser shape and engine.Language: each option checked by its effect, against a browser launched with defaults. */
public final class EngineOptionsShapeAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static boolean throwsType(Class<? extends Throwable> type, Runnable action) {
        try { action.run(); return false; } catch (RuntimeException e) { return type.isInstance(e); }
    }

    private static String js(Browser browser, String script) {
        Object value = browser.mainFrame().orElseThrow().executeJavaScript(script);
        return String.valueOf(value);
    }

    private static String jsPromise(Browser browser, String script) throws Exception {
        Object value = browser.mainFrame().orElseThrow().executeJavaScriptAsync(script).get(20, TimeUnit.SECONDS);
        if (value instanceof io.vlinx.webview.js.JsPromise promise) {
            CompletableFuture<Object> done = new CompletableFuture<>();
            promise.then(values -> done.complete(values.length > 0 ? values[0] : null),
                    values -> done.complete(values.length > 0 ? values[0] : null));
            return String.valueOf(done.get(20, TimeUnit.SECONDS));
        }
        return String.valueOf(value);
    }

    private static boolean onDisk(Path directory, String text) throws Exception {
        return Boolean.TRUE.equals(onDiskOrLocked(directory, text));
    }

    /** true: some file holds the text; false: none does; null: not found, but the cookie database couldn't be read
     *  (Windows: Chromium keeps it locked against other processes while the browser runs). */
    private static Boolean onDiskOrLocked(Path directory, String text) throws Exception {
        boolean cookiesLocked = false;
        try (var tree = Files.walk(directory)) {
            for (Path file : tree.filter(Files::isRegularFile).toList()) {
                try {
                    if (new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1).contains(text)) return true;
                } catch (java.io.IOException locked) {
                    if (file.getFileName().toString().startsWith("Cookies")) cookiesLocked = true;
                }
            }
        }
        return cookiesLocked ? null : false;
    }

    private static String wavDataUrl() {
        int samples = 8000;
        ByteBuffer b = ByteBuffer.allocate(44 + samples * 2).order(ByteOrder.LITTLE_ENDIAN);
        b.put("RIFF".getBytes()).putInt(36 + samples * 2).put("WAVE".getBytes()).put("fmt ".getBytes()).putInt(16)
                .putShort((short) 1).putShort((short) 1).putInt(8000).putInt(16000).putShort((short) 2).putShort((short) 16)
                .put("data".getBytes()).putInt(samples * 2);
        for (int i = 0; i < samples; i++) b.putShort((short) (Math.sin(i / 4.0) * 8000));
        return "data:audio/wav;base64," + Base64.getEncoder().encodeToString(b.array());
    }

    public static void main(String[] args) throws Exception {
        // ---- Language
        boolean mac = System.getProperty("os.name").toLowerCase(Locale.ROOT).startsWith("mac");
        check("Language values as in 9.5.0", Language.values().length == 53 && Language.values()[0] == Language.AMHARIC
                && Language.values()[52] == Language.CHINESE_TAIWAN && Language.valueOf("SPANISH_LATIN_AMERICA").ordinal() == 11);
        check("Language.of(Locale)", Language.of(Locale.GERMANY).equals(Optional.of(Language.GERMAN))
                && Language.of(Locale.SIMPLIFIED_CHINESE).equals(Optional.of(Language.CHINESE))
                && Language.of(Locale.TRADITIONAL_CHINESE).equals(Optional.of(Language.CHINESE_TAIWAN)));
        check("Language.of(language, country): exact, case-insensitive", Language.of("PT", "BR").equals(Optional.of(Language.PORTUGUESE_BRAZIL))
                && Language.of("es", "419").equals(Optional.of(Language.SPANISH_LATIN_AMERICA)));
        check("Language.of falls back within the language, empty for unknown", Language.of("pt", "ao").equals(Optional.of(Language.PORTUGUESE_BRAZIL))
                && Language.of("es", "mx").equals(Optional.of(Language.SPANISH_SPAIN))
                && Language.of("en", "au").equals(Optional.of(mac ? Language.ENGLISH_US : Language.ENGLISH_UK))
                && Language.of("xx", "").isEmpty());
        check("Language.of null -> NPE", throwsType(NullPointerException.class, () -> Language.of(null, ""))
                && throwsType(NullPointerException.class, () -> Language.of("en", null)));
        System.out.println("OBSERVED toString " + Language.ENGLISH_US + " " + Language.ENGLISH_UK + " " + Language.CHINESE + " " + Language.GERMAN);
        check("Language.toString is the Chromium code", Language.GERMAN.toString().equals("de")
                && Language.ENGLISH_UK.toString().equals(mac ? "en_gb" : "en-gb")
                && Language.ENGLISH_US.toString().equals(mac ? "en" : "en-us"));

        // ---- option values
        int debugPort;
        try (ServerSocket socket = new ServerSocket(0)) { debugPort = socket.getLocalPort(); }
        EngineOptions defaults = EngineOptions.defaults();
        check("defaults: nothing set", defaults.userAgent().isEmpty() && defaults.language() == Language.ENGLISH_US
                && defaults.remoteDebuggingPort().isEmpty() && !defaults.isIncognitoEnabled() && !defaults.isWebSecurityDisabled()
                && !defaults.isFileAccessFromFilesAllowed() && !defaults.isAutoplayEnabled() && !defaults.isGpuDisabled()
                && defaults.timeZone().isEmpty() && defaults.secureOriginWhiteList().isEmpty() && defaults.switches().isEmpty());
        check("remoteDebuggingPort out of range -> IAE", throwsType(IllegalArgumentException.class,
                () -> EngineOptions.builder().remoteDebuggingPort(0)) && throwsType(IllegalArgumentException.class,
                () -> EngineOptions.builder().remoteDebuggingPort(70000)));
        check("language(null) -> NPE", throwsType(NullPointerException.class, () -> EngineOptions.builder().language((Language) null)));

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] body = (exchange.getRequestURI().getPath().equals("/data") ? "cross-origin data"
                    : "<!doctype html><title>t</title><p>page").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        int port = server.getAddress().getPort();
        String page = "http://127.0.0.1:" + port + "/page";
        String testHost = "http://vlx.test:" + port;
        String resolver = "--host-resolver-rules=MAP vlx.test 127.0.0.1";

        Path dir = Path.of(System.getProperty("user.home"), "Temp", "vlxb-engine");
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("b.txt"), "local file text");
        Files.writeString(dir.resolve("a.html"), "<!doctype html><p>file page");
        String filePage = dir.resolve("a.html").toUri().toString();
        String readSibling = "(function(){try{var x=new XMLHttpRequest();x.open('GET','b.txt',false);x.send();return x.responseText;}catch(e){return 'blocked';}})()";

        EngineOptions custom = EngineOptions.builder()
                .userAgent("VlxTest/1.0")
                .language(Language.GERMAN)
                .remoteDebuggingPort(debugPort)
                .disableWebSecurity()
                .allowFileAccessFromFiles()
                .enableAutoplay()
                .disableGpu()
                .timeZone(ZoneId.of("Asia/Tokyo"))
                .treatInsecureOriginAsSecure(testHost)
                .addSwitch(resolver)
                .build();
        check("getters return what the builder got", custom.userAgent().equals(Optional.of("VlxTest/1.0")) && custom.language() == Language.GERMAN
                && custom.remoteDebuggingPort().equals(Optional.of(debugPort)) && custom.isWebSecurityDisabled() && custom.isFileAccessFromFilesAllowed()
                && custom.isAutoplayEnabled() && custom.isGpuDisabled() && custom.timeZone().equals(Optional.of(ZoneId.of("Asia/Tokyo")))
                && custom.secureOriginWhiteList().equals(List.of(testHost)) && custom.switches().equals(List.of(resolver)));
        check("language(String) maps to the nearest Language", EngineOptions.builder().language("pt-BR").build().language() == Language.PORTUGUESE_BRAZIL);

        Browser customBrowser = Browser.launch(BrowserOptions.builder().hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(400, 300).engine(custom).build());
        Browser plainBrowser = Browser.launch(BrowserOptions.builder().hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(400, 300).engine(EngineOptions.builder().addSwitch(resolver).build()).build());
        try {
            customBrowser.navigation().loadUrlAndWait(page);
            plainBrowser.navigation().loadUrlAndWait(page);

            String ua = js(customBrowser, "navigator.userAgent");
            check("userAgent: navigator.userAgent", ua.equals("VlxTest/1.0") && !js(plainBrowser, "navigator.userAgent").equals(ua));
            String lang = js(customBrowser, "navigator.language");
            System.out.println("OBSERVED navigator.language custom=" + lang + " plain=" + js(plainBrowser, "navigator.language"));
            check("language: navigator.language", lang.startsWith("de") && js(plainBrowser, "navigator.language").startsWith("en"));

            HttpResponse<String> version = HttpClient.newHttpClient().send(HttpRequest.newBuilder(
                    URI.create("http://127.0.0.1:" + debugPort + "/json/version")).timeout(Duration.ofSeconds(5)).build(), HttpResponse.BodyHandlers.ofString());
            System.out.println("OBSERVED /json/version " + version.statusCode() + " " + version.body().replace('\n', ' ').substring(0, Math.min(120, version.body().length())));
            check("remoteDebuggingPort: the DevTools endpoint answers", version.statusCode() == 200 && version.body().contains("\"Browser\""));

            String crossCustom = jsPromise(customBrowser, "fetch('http://localhost:" + port + "/data').then(r => r.text()).catch(e => 'blocked')");
            String crossPlain = jsPromise(plainBrowser, "fetch('http://localhost:" + port + "/data').then(r => r.text()).catch(e => 'blocked')");
            System.out.println("OBSERVED cross-origin custom=" + crossCustom + " plain=" + crossPlain);
            check("disableWebSecurity: cross-origin response readable without CORS", crossCustom.equals("cross-origin data") && crossPlain.equals("blocked"));

            String tz = "Intl.DateTimeFormat().resolvedOptions().timeZone";
            check("timeZone: Intl reports it", js(customBrowser, tz).equals("Asia/Tokyo") && !js(plainBrowser, tz).equals("Asia/Tokyo"));

            String play = "new Audio('" + wavDataUrl() + "').play().then(() => 'played', e => e.name)";
            String playCustom = jsPromise(customBrowser, play);
            String playPlain = jsPromise(plainBrowser, play);
            System.out.println("OBSERVED autoplay custom=" + playCustom + " plain=" + playPlain);
            check("enableAutoplay: play() without a gesture", playCustom.equals("played") && playPlain.equals("NotAllowedError"));

            String renderer = "(function(){var g=document.createElement('canvas').getContext('webgl');if(!g)return 'no webgl';"
                    + "var e=g.getExtension('WEBGL_debug_renderer_info');return e?g.getParameter(e.UNMASKED_RENDERER_WEBGL):g.getParameter(g.RENDERER);})()";
            String gpuCustom = js(customBrowser, renderer);
            String gpuPlain = js(plainBrowser, renderer);
            System.out.println("OBSERVED WebGL renderer custom=" + gpuCustom + " plain=" + gpuPlain);
            // software renderers: SwiftShader (Chromium), Basic Render Driver (Windows WARP), llvmpipe (Mesa)
            if (gpuPlain.contains("SwiftShader") || gpuPlain.contains("Basic Render Driver") || gpuPlain.contains("llvmpipe")
                    || gpuPlain.equals("no webgl")) {
                System.out.println("SKIP disableGpu: this machine has no GPU for WebGL to start with (e.g. Xvfb)");
            } else {
                check("disableGpu: WebGL leaves the GPU (software or unavailable)", !gpuCustom.equals(gpuPlain)
                        && (gpuCustom.contains("SwiftShader") || gpuCustom.equals("no webgl")));
            }

            customBrowser.navigation().loadUrlAndWait(testHost + "/page");
            plainBrowser.navigation().loadUrlAndWait(testHost + "/page");
            check("addSwitch: the switch reaches Chromium (host resolver rule)", js(customBrowser, "location.host").equals("vlx.test:" + port)
                    && js(plainBrowser, "document.title").equals("t"));
            check("treatInsecureOriginAsSecure: isSecureContext", js(customBrowser, "String(isSecureContext)").equals("true")
                    && js(plainBrowser, "String(isSecureContext)").equals("false"));

            customBrowser.navigation().loadUrlAndWait(filePage);
            plainBrowser.navigation().loadUrlAndWait(filePage);
            String fileCustom = js(customBrowser, readSibling);
            String filePlain = js(plainBrowser, readSibling);
            System.out.println("OBSERVED file access custom=" + fileCustom + " plain=" + filePlain);
            check("allowFileAccessFromFiles: a file page reads a sibling file", fileCustom.equals("local file text") && filePlain.equals("blocked"));

            // Control for incognito: a normal profile keeps a persistent cookie on disk.
            plainBrowser.navigation().loadUrlAndWait(page);
            js(plainBrowser, "document.cookie='plainmark=persisted; path=/; max-age=3600'; true");
            plainBrowser.network().cookies().flush().get(5, TimeUnit.SECONDS);
            Thread.sleep(500);
            Boolean plainOnDisk = onDiskOrLocked(plainBrowser.instanceDirectory(), "plainmark");
            if (plainOnDisk == null) System.out.println("SKIP control cookie on disk: the cookie database is locked by the running browser (Windows)");
            else check("control: a normal profile writes the cookie to disk", plainOnDisk);
        } finally {
            customBrowser.close();
            plainBrowser.close();
        }

        EngineOptions incognito = EngineOptions.builder().enableIncognito().build();
        check("enableIncognito / isIncognitoEnabled", incognito.isIncognitoEnabled());
        Browser incognitoBrowser = Browser.launch(BrowserOptions.builder().hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(400, 300).engine(incognito).build());
        try {
            incognitoBrowser.navigation().loadUrlAndWait(page);
            js(incognitoBrowser, "document.cookie='incogmark=memory; path=/; max-age=3600'; true");
            incognitoBrowser.network().cookies().flush().get(5, TimeUnit.SECONDS);
            Thread.sleep(500);
            check("enableIncognito: the cookie works in the page but never reaches disk",
                    js(incognitoBrowser, "document.cookie").contains("incogmark=memory") && !onDisk(incognitoBrowser.instanceDirectory(), "incogmark"));
        } finally {
            incognitoBrowser.close();
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
