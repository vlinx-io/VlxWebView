package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.BrowserSettings;
import io.vlinx.webview.WebRtcIpHandlingPolicy;
import io.vlinx.webview.navigation.Navigation;
import io.vlinx.webview.ui.Color;
import io.vlinx.webview.ui.Font;
import io.vlinx.webview.ui.FontSizeInPixels;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;

/** Runtime BrowserSettings: every setter checked by its effect on a real page. */
public final class SettingsAcceptance {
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

    private static String jsPromise(String script) throws Exception {
        Object value = browser.mainFrame().orElseThrow().executeJavaScriptAsync(script).get(20, TimeUnit.SECONDS);
        if (value instanceof io.vlinx.webview.js.JsPromise promise) {
            CompletableFuture<Object> done = new CompletableFuture<>();
            promise.then(values -> done.complete(values.length > 0 ? values[0] : null),
                    values -> done.complete(values.length > 0 ? values[0] : null));
            return String.valueOf(done.get(20, TimeUnit.SECONDS));
        }
        return String.valueOf(value);
    }

    private static int centerPixel() throws Exception {
        var frames = browser.frameBuffer();
        int[] pixels = new int[frames.width() * frames.height()];
        for (int i = 0; i < 40; i++) {
            if (frames.poll(pixels)) break;
            Thread.sleep(50);
        }
        return pixels[(frames.height() / 2) * frames.width() + frames.width() / 2];
    }

    private static String width(String family) {
        return js("(function(){var s=document.createElement('span');s.style.fontFamily=\"" + family + "\";s.style.fontSize='20px';"
                + "s.textContent='iiiiiWWWWWmmmmm';document.body.appendChild(s);var w=s.getBoundingClientRect().width;s.remove();return String(w);})()");
    }

    public static void main(String[] args) throws Exception {
        check("unbound settings refuse live calls", throwsType(IllegalStateException.class, () -> BrowserSettings.defaults().enableJavaScript())
                && throwsType(IllegalStateException.class, () -> BrowserSettings.defaults().isJavaScriptEnabled()));
        List<Font> fonts = BrowserSettings.defaults().fontList();
        check("fontList lists installed font families", fonts.size() > 10 && fonts.stream().anyMatch(f -> f.fontName().equals("Courier New")));

        BufferedImage image = new BufferedImage(20, 20, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageIO.write(image, "png", png);
        AtomicInteger imageRequests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            byte[] body;
            String type;
            if (path.startsWith("/img")) {
                imageRequests.incrementAndGet();
                body = png.toByteArray();
                type = "image/png";
            } else if (path.startsWith("/blank")) {
                body = "<!doctype html><body>".getBytes(StandardCharsets.UTF_8);
                type = "text/html";
            } else if (path.startsWith("/latin")) {
                body = new byte[]{'<', 'p', ' ', 'i', 'd', '=', 'e', '>', (byte) 0xE9, '<', '/', 'p', '>'};
                type = "text/html";
            } else {
                body = ("<!doctype html><title>" + path + "</title><p id=p>text</p><img id=i src='/img" + path.replace('/', '-') + ".png'>"
                        + "<script>document.title='js ran'</script>").getBytes(StandardCharsets.UTF_8);
                type = "text/html; charset=utf-8";
            }
            exchange.getResponseHeaders().add("Content-Type", type);
            exchange.getResponseHeaders().add("Cache-Control", "no-store");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(400, 300).build());
        Navigation nav = browser.navigation();
        try {
            BrowserSettings settings = browser.settings();
            check("settings() is one live object bound to the browser", settings == browser.settings() && settings.browser() == browser);
            check("bound settings still equal the launch configuration", settings.equals(BrowserSettings.defaults()));

            // JavaScript
            check("isJavaScriptEnabled by default", settings.isJavaScriptEnabled());
            settings.disableJavaScript();
            nav.loadUrlAndWait(base + "/nojs");
            check("disableJavaScript: page scripts no longer run", !settings.isJavaScriptEnabled() && browser.title().equals("/nojs"));
            settings.enableJavaScript();
            nav.loadUrlAndWait(base + "/js");
            check("enableJavaScript: page scripts run again", settings.isJavaScriptEnabled() && browser.title().equals("js ran"));

            // Default encoding
            nav.loadUrlAndWait(base + "/latin1");
            String before = js("document.getElementById('e').textContent") + " " + js("document.characterSet");
            System.out.println("OBSERVED unlabeled page: " + before + ", defaultEncoding " + settings.defaultEncoding());
            check("defaultEncoding is not changeable at runtime", throwsType(UnsupportedOperationException.class, () -> settings.defaultEncoding("windows-1251")));

            // Images
            check("isAllowLoadingImagesAutomatically / isImagesEnabled by default", settings.isAllowLoadingImagesAutomatically() && settings.isImagesEnabled());
            imageRequests.set(0);
            settings.disallowLoadingImagesAutomatically();
            nav.loadUrlAndWait(base + "/noauto");
            Thread.sleep(500);
            String noAuto = js("String(document.getElementById('i').naturalWidth)");
            System.out.println("OBSERVED no automatic loading: requests=" + imageRequests.get() + " naturalWidth=" + noAuto);
            check("disallowLoadingImagesAutomatically: the image is not fetched", !settings.isAllowLoadingImagesAutomatically()
                    && imageRequests.get() == 0 && noAuto.equals("0"));
            settings.allowLoadingImagesAutomatically();
            nav.loadUrlAndWait(base + "/auto");
            Thread.sleep(300);
            System.out.println("OBSERVED automatic loading back: requests=" + imageRequests.get() + " naturalWidth=" + js("String(document.getElementById('i').naturalWidth)"));
            check("allowLoadingImagesAutomatically: fetched and decoded", settings.isAllowLoadingImagesAutomatically()
                    && imageRequests.get() >= 1 && js("String(document.getElementById('i').naturalWidth)").equals("20"));
            settings.disableImages();
            nav.loadUrlAndWait(base + "/noimages");
            Thread.sleep(500);
            String noImages = js("String(document.getElementById('i').naturalWidth)");
            System.out.println("OBSERVED images disabled: requests=" + imageRequests.get() + " naturalWidth=" + noImages);
            check("disableImages: the image is not shown", !settings.isImagesEnabled() && noImages.equals("0"));
            settings.enableImages();
            nav.loadUrlAndWait(base + "/images");
            Thread.sleep(300);
            check("enableImages: shown again", settings.isImagesEnabled() && js("String(document.getElementById('i').naturalWidth)").equals("20"));

            // Plugins
            String pluginsOn = js("navigator.plugins.length + ' ' + navigator.pdfViewerEnabled");
            settings.disablePlugins();
            nav.loadUrlAndWait(base + "/noplugins");
            String pluginsOff = js("navigator.plugins.length + ' ' + navigator.pdfViewerEnabled");
            System.out.println("OBSERVED plugins on: " + pluginsOn + " off: " + pluginsOff);
            check("disablePlugins: navigator.plugins empty, no PDF viewer", !settings.isPluginsEnabled() && pluginsOff.equals("0 false")
                    && !pluginsOn.startsWith("0"));
            settings.enablePlugins();
            nav.loadUrlAndWait(base + "/plugins");
            check("enablePlugins: back", settings.isPluginsEnabled() && js("navigator.plugins.length + ' ' + navigator.pdfViewerEnabled").equals(pluginsOn));

            // Clipboard: only the launch configuration counts.
            check("clipboard access is not changeable at runtime", !settings.isAllowJavaScriptAccessClipboard()
                    && throwsType(UnsupportedOperationException.class, settings::allowJavaScriptAccessClipboard));

            // Cookies from script
            check("isAllowJavaScriptAccessCookies by default", settings.isAllowJavaScriptAccessCookies());
            settings.disallowJavaScriptAccessCookies();
            String blocked = js("document.cookie='a=1'; '[' + document.cookie + ']'");
            settings.allowJavaScriptAccessCookies();
            String open = js("document.cookie='b=2'; '[' + document.cookie + ']'");
            System.out.println("OBSERVED document.cookie blocked " + blocked + " allowed " + open);
            check("disallowJavaScriptAccessCookies: document.cookie reads empty and ignores writes", blocked.equals("[]"));
            check("allowJavaScriptAccessCookies: works again", settings.isAllowJavaScriptAccessCookies() && open.contains("b=2") && !open.contains("a=1"));

            // Scrollbars
            nav.loadUrlAndWait(base + "/scroll");
            // macOS draws overlay scrollbars that take no space; styled scrollbars do.
            js("document.body.style.height='3000px'; document.body.style.width='3000px';"
                    + " var st=document.createElement('style'); st.textContent='::-webkit-scrollbar{width:15px;height:15px;background:#c00}';"
                    + " document.head.appendChild(st); true");
            Thread.sleep(200);
            String shown = js("String(innerWidth - document.documentElement.clientWidth)");
            settings.hideScrollbars();
            boolean hiddenFlag = settings.scrollbarsHidden();
            Thread.sleep(300);
            String hiddenSameDoc = js("String(innerWidth - document.documentElement.clientWidth)");
            nav.loadUrlAndWait(base + "/scroll2");
            js("document.body.style.height='3000px'; document.body.style.width='3000px';"
                    + " var st=document.createElement('style'); st.textContent='::-webkit-scrollbar{width:15px;height:15px;background:#c00}';"
                    + " document.head.appendChild(st); true");
            Thread.sleep(200);
            System.out.println("OBSERVED hidden in the same document " + hiddenSameDoc);
            String hidden = js("String(innerWidth - document.documentElement.clientWidth)");
            String scrolled = js("scrollTo(0, 500); String(scrollY)");
            settings.showScrollbars();
            nav.loadUrlAndWait(base + "/scroll3");
            js("document.body.style.height='3000px'; document.body.style.width='3000px';"
                    + " var st=document.createElement('style'); st.textContent='::-webkit-scrollbar{width:15px;height:15px;background:#c00}';"
                    + " document.head.appendChild(st); true");
            Thread.sleep(200);
            String back = js("String(innerWidth - document.documentElement.clientWidth)");
            System.out.println("OBSERVED scrollbar width shown=" + shown + " hidden=" + hidden + " back=" + back + " scrollY=" + scrolled);
            check("hideScrollbars: from the next load no scrollbar space, page still scrolls", hiddenFlag && hidden.equals("0") && scrolled.equals("500") && !shown.equals("0"));
            check("showScrollbars / scrollbarsHidden", !settings.scrollbarsHidden() && back.equals(shown));

            // Background
            nav.loadUrlAndWait(base + "/blank");
            int white = centerPixel();
            settings.defaultBackgroundColor(Color.rgb(1f, 0f, 0f));
            // a frame drawn before the change can still be the next one delivered; keep reading for a while
            int red = centerPixel();
            for (long until = System.currentTimeMillis() + 3000; (red & 0xFFFFFF) != 0xFF0000 && System.currentTimeMillis() < until; ) {
                Thread.sleep(100);
                red = centerPixel();
            }
            System.out.printf("OBSERVED background white=%08x red=%08x%n", white, red);
            check("defaultBackgroundColor: blank page painted with it", (red & 0xFFFFFF) == 0xFF0000 && settings.defaultBackgroundColor().red() == 1f);
            settings.enableTransparentBackground();
            int clear = centerPixel();
            for (long until = System.currentTimeMillis() + 3000; (clear >>> 24) != 0 && System.currentTimeMillis() < until; ) {
                Thread.sleep(100);
                clear = centerPixel();
            }
            System.out.printf("OBSERVED transparent=%08x%n", clear);
            check("enableTransparentBackground: alpha 0", settings.isTransparentBackgroundEnabled() && (clear >>> 24) == 0);
            settings.disableTransparentBackground();
            int opaque = centerPixel();
            for (long until = System.currentTimeMillis() + 3000; opaque != 0xFFFFFFFF && System.currentTimeMillis() < until; ) {
                Thread.sleep(100);
                opaque = centerPixel();
            }
            check("disableTransparentBackground: opaque white", !settings.isTransparentBackgroundEnabled() && opaque == 0xFFFFFFFF);

            // Font size
            nav.loadUrlAndWait(base + "/fonts");
            check("defaultFontSize 16 by default", settings.defaultFontSize().value() == 16);
            settings.defaultFontSize(FontSizeInPixels.of(24));
            Thread.sleep(300);
            check("defaultFontSize: text without a size grows", settings.defaultFontSize().value() == 24
                    && js("getComputedStyle(document.getElementById('p')).fontSize").equals("24px"));
            settings.defaultFontSize(FontSizeInPixels.of(16));

            // Fonts: generic families render with the chosen font
            Font courier = fonts.stream().filter(f -> f.fontName().equals("Courier New")).findFirst().orElseThrow();
            Font georgia = fonts.stream().filter(f -> f.fontName().equals("Georgia")).findFirst().orElseThrow();
            String courierWidth = width("Courier New");
            String georgiaWidth = width("Georgia");
            System.out.println("OBSERVED widths courier=" + courierWidth + " georgia=" + georgiaWidth + " standard=" + settings.standardFont()
                    + " serif=" + settings.serifFont() + " sans=" + settings.sansSerifFont() + " fixed=" + settings.fixedWidthFont() + " math=" + settings.mathematicalFont());
            settings.standardFont(courier);
            settings.serifFont(courier);
            settings.sansSerifFont(courier);
            settings.fixedWidthFont(georgia);
            settings.mathematicalFont(courier);
            nav.loadUrlAndWait(base + "/fonts2");
            String standardWidth = js("(function(){var s=document.createElement('span');s.style.fontSize='20px';s.textContent='iiiiiWWWWWmmmmm';"
                    + "document.body.appendChild(s);var w=s.getBoundingClientRect().width;s.remove();return String(w);})()");
            System.out.println("OBSERVED after: standard=" + standardWidth + " serif=" + width("serif") + " sans=" + width("sans-serif")
                    + " mono=" + width("monospace") + " math=" + width("math"));
            check("standardFont: unstyled text uses it", settings.standardFont().equals(courier) && standardWidth.equals(courierWidth));
            check("serifFont: font-family serif uses it", settings.serifFont().equals(courier) && width("serif").equals(courierWidth));
            check("sansSerifFont: font-family sans-serif uses it", settings.sansSerifFont().equals(courier) && width("sans-serif").equals(courierWidth));
            check("fixedWidthFont: font-family monospace uses it", settings.fixedWidthFont().equals(georgia) && width("monospace").equals(georgiaWidth));
            check("mathematicalFont: font-family math uses it", settings.mathematicalFont().equals(courier) && width("math").equals(courierWidth));

            // WebRTC
            String gather = "new Promise(r => { const pc = new RTCPeerConnection(); const c = []; pc.onicecandidate = e => { if (e.candidate) c.push(e.candidate.type); };"
                    + " pc.createDataChannel('x'); pc.createOffer().then(o => pc.setLocalDescription(o)); setTimeout(() => { pc.close(); r(c.join(',')); }, 2500); })";
            check("webRtcIpHandlingPolicy DEFAULT", settings.webRtcIpHandlingPolicy() == WebRtcIpHandlingPolicy.DEFAULT);
            String candidates = jsPromise(gather);
            settings.webRtcIpHandlingPolicy(WebRtcIpHandlingPolicy.DISABLE_NON_PROXIED_UDP);
            String none = jsPromise(gather);
            System.out.println("OBSERVED ICE candidates default=[" + candidates + "] disable_non_proxied_udp=[" + none + "]");
            check("webRtcIpHandlingPolicy DISABLE_NON_PROXIED_UDP: no host candidates", settings.webRtcIpHandlingPolicy() == WebRtcIpHandlingPolicy.DISABLE_NON_PROXIED_UDP
                    && candidates.contains("host") && !none.contains("host"));
            settings.webRtcIpHandlingPolicy(WebRtcIpHandlingPolicy.DEFAULT);
        } finally {
            browser.close();
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
