package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.CloseOptions;
import io.vlinx.webview.ContextMenuParams;
import io.vlinx.webview.MouseButton;
import io.vlinx.webview.SavePageType;
import io.vlinx.webview.browser.callback.BeforeUnloadCallback;
import io.vlinx.webview.browser.callback.StartDownloadCallback;
import io.vlinx.webview.navigation.Navigation;
import io.vlinx.webview.spellcheck.Language;
import io.vlinx.webview.ui.Bitmap;
import io.vlinx.webview.ui.Size;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;

/** Browser.focus/unfocus/resize/size/bitmap/favicon/saveWebPage/downloadUrl/replaceMisspelledWord/close(CloseOptions) on real pages. */
public final class BrowserMethodsAcceptance {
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

    private static String js(String script) {
        Object value = browser.mainFrame().orElseThrow().executeJavaScript(script);
        return String.valueOf(value);
    }

    private static void mouse(int x, int y, MouseButton button) throws Exception {
        browser.sendMouseMove(x, y, 0).get(5, TimeUnit.SECONDS);
        browser.sendMousePress(x, y, button, 1, 0).get(5, TimeUnit.SECONDS);
        Thread.sleep(60);
        browser.sendMouseRelease(x, y, button, 1, 0).get(5, TimeUnit.SECONDS);
    }

    private static int[] center(String id) {
        String[] parts = js("(function(){var r=document.getElementById('" + id + "').getBoundingClientRect();"
                + "return Math.round(r.left+r.width/2)+','+Math.round(r.top+r.height/2);})()").split(",");
        return new int[]{Integer.parseInt(parts[0]), Integer.parseInt(parts[1])};
    }

    private static int argbAt(Bitmap bitmap, int x, int y) {
        byte[] p = bitmap.pixels();
        int at = (y * bitmap.width() + x) * 4;
        return (p[at + 3] & 0xFF) << 24 | (p[at + 2] & 0xFF) << 16 | (p[at + 1] & 0xFF) << 8 | (p[at] & 0xFF);
    }

    public static void main(String[] args) throws Exception {
        check("CloseOptions.newBuilder / shouldFireBeforeUnload", !CloseOptions.newBuilder().build().shouldFireBeforeUnload()
                && CloseOptions.newBuilder().fireBeforeUnload().build().shouldFireBeforeUnload());

        BufferedImage icon = new BufferedImage(16, 16, BufferedImage.TYPE_INT_RGB);
        for (int x = 0; x < 16; x++) for (int y = 0; y < 16; y++) icon.setRGB(x, y, Color.GREEN.getRGB());
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageIO.write(icon, "png", png);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            byte[] body;
            String type = "text/html; charset=utf-8";
            if (path.equals("/icon.png")) {
                body = png.toByteArray();
                type = "image/png";
            } else if (path.startsWith("/file.bin")) {
                body = "binary".getBytes(StandardCharsets.UTF_8);
                type = "application/octet-stream";
                exchange.getResponseHeaders().add("Content-Disposition", "attachment; filename=file.bin");
            } else if (path.equals("/red")) {
                body = "<!doctype html><body style='margin:0;background:#f00'>".getBytes(StandardCharsets.UTF_8);
            } else if (path.equals("/unload")) {
                body = "<!doctype html><p>stay<script>addEventListener('beforeunload', e => { e.preventDefault(); e.returnValue = ''; })</script>"
                        .getBytes(StandardCharsets.UTF_8);
            } else {
                body = ("<!doctype html><head><link rel=icon href='/icon.png'><title>page</title></head>"
                        + "<body><p id=marker>saved marker</p>"
                        + "<div id=box contenteditable spellcheck=true style='width:300px;height:60px;font-size:20px'>This <span id=bad>sentense</span> here</div>")
                        .getBytes(StandardCharsets.UTF_8);
            }
            exchange.getResponseHeaders().add("Content-Type", type);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        Path dir = Path.of(System.getProperty("user.home"), "Temp", "vlxb-browser");
        Files.createDirectories(dir);
        browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(400, 300).build());
        Navigation nav = browser.navigation();
        List<BrowserEvent> events = new CopyOnWriteArrayList<>();
        browser.addListener(events::add);
        try {
            check("settings() is bound to this browser", browser.settings().browser() == browser);
            if (spellCheckReady(browser)) waitForSpellCheck();
            nav.loadUrlAndWait(base + "/page");

            // focus / unfocus
            browser.focus();
            boolean focused = waitFor(() -> js("String(document.hasFocus())").equals("true"), 3000);
            browser.unfocus();
            boolean blurred = waitFor(() -> js("String(document.hasFocus())").equals("false"), 3000);
            check("focus(): document.hasFocus() becomes true", focused);
            check("unfocus(): document.hasFocus() becomes false", blurred);

            // size / resize
            check("size() is the launch size", browser.size().equals(Size.of(400, 300)));
            browser.resize(500, 350);
            check("resize(int, int): size() and the page viewport follow", browser.size().equals(Size.of(500, 350))
                    && waitFor(() -> js("innerWidth + 'x' + innerHeight").equals("500x350"), 3000));
            browser.resize(Size.of(420, 260));
            check("resize(Size)", browser.size().equals(Size.of(420, 260))
                    && waitFor(() -> js("innerWidth + 'x' + innerHeight").equals("420x260"), 3000));
            check("resize with a non-positive size -> IAE", throwsType(IllegalArgumentException.class, () -> browser.resize(0, 10))
                    && throwsType(NullPointerException.class, () -> browser.resize(null)));

            // bitmap
            nav.loadUrlAndWait(base + "/red");
            Thread.sleep(500);
            Bitmap shot = browser.bitmap();
            int scale = shot.width() / browser.size().width();
            System.out.printf("OBSERVED bitmap %dx%d (scale %d) center=%08x%n", shot.width(), shot.height(), scale, argbAt(shot, shot.width() / 2, shot.height() / 2));
            check("bitmap(): physical-pixel copy of what is on screen", shot.width() == 420 * scale && shot.height() == 260 * scale
                    && (argbAt(shot, shot.width() / 2, shot.height() / 2) & 0xFFFFFF) == 0xFF0000);
            var frames = browser.frameBuffer();
            int[] sink = new int[frames.width() * frames.height()];
            while (frames.poll(sink)) Thread.sleep(20);          // the view has seen everything so far
            js("document.body.style.background='#00f'; true");
            boolean blue = waitFor(() -> (argbAt(browser.bitmap(), 10, 10) & 0xFFFFFF) == 0x0000FF, 3000);
            check("bitmap() does not consume frames from the view", blue && frames.poll(sink));

            // favicon
            nav.loadUrlAndWait(base + "/page");
            boolean iconEvent = waitFor(() -> events.stream().anyMatch(e -> e instanceof BrowserEvent.FaviconChanged), 5000);
            Bitmap favicon = browser.favicon();
            System.out.printf("OBSERVED favicon event=%s %dx%d%n", iconEvent, favicon.width(), favicon.height());
            check("favicon(): the page icon", favicon.width() == 16 && favicon.height() == 16
                    && (argbAt(favicon, 8, 8) & 0xFFFFFF) == 0x00FF00);

            // saveWebPage
            Path html = dir.resolve("saved.html");
            Path mhtml = dir.resolve("saved.mhtml");
            Files.deleteIfExists(html);
            Files.deleteIfExists(mhtml);
            check("saveWebPage ONLY_HTML", browser.saveWebPage(html, dir, SavePageType.ONLY_HTML)
                    && Files.readString(html).contains("saved marker"));
            check("saveWebPage MHTML", browser.saveWebPage(mhtml, dir, SavePageType.MHTML)
                    && Files.readString(mhtml).contains("MIME-Version") && Files.readString(mhtml).contains("saved marker"));

            // downloadUrl
            AtomicReference<String> started = new AtomicReference<>();
            Path target = dir.resolve("downloaded.bin");
            Files.deleteIfExists(target);
            browser.set(StartDownloadCallback.class, (params, action) -> { started.set(params.download().target().url()); action.download(target); });
            browser.downloadUrl(base + "/file.bin?x=1");
            check("downloadUrl: the download starts and lands", waitFor(() -> started.get() != null, 5000)
                    && started.get().equals(base + "/file.bin?x=1") && waitFor(() -> {
                        try { return Files.exists(target) && Files.readString(target).equals("binary"); } catch (Exception e) { return false; }
                    }, 10000));
            browser.remove(StartDownloadCallback.class);

            // replaceMisspelledWord
            if (spellCheckReady(browser)) {
                browser.focus();
                int[] box = center("box");
                mouse(box[0], box[1], MouseButton.LEFT);
                int[] bad = center("bad");
                ContextMenuParams menu = null;
                for (int i = 0; i < 15 && menu == null; i++) {
                    Thread.sleep(1000);
                    events.clear();
                    mouse(bad[0], bad[1], MouseButton.RIGHT);
                    waitFor(() -> events.stream().anyMatch(e -> e instanceof BrowserEvent.ContextMenuRequested), 2000);
                    menu = events.stream().filter(e -> e instanceof BrowserEvent.ContextMenuRequested)
                            .map(e -> ((BrowserEvent.ContextMenuRequested) e).params())
                            .filter(p -> p.misspelledWord().equals("sentense")).findFirst().orElse(null);
                }
                check("right click lands on the misspelled word", menu != null);
                browser.replaceMisspelledWord("sentence");
                check("replaceMisspelledWord: the page text changes", waitFor(() -> {
                    String text = js("document.getElementById('box').innerText");
                    return text.contains("This sentence here") && !text.contains("sentense");
                }, 3000));
            }
            check("replaceMisspelledWord(null) -> NPE", throwsType(NullPointerException.class, () -> browser.replaceMisspelledWord(null)));

            // close(CloseOptions) runs beforeunload; close() does not
            AtomicInteger asked = new AtomicInteger();
            browser.set(BeforeUnloadCallback.class, (params, action) -> { asked.incrementAndGet(); action.stay(); });
            nav.loadUrlAndWait(base + "/unload");
            browser.focus();
            mouse(40, 20, MouseButton.LEFT);
            Thread.sleep(300);
            browser.close(CloseOptions.newBuilder().fireBeforeUnload().build());
            check("close(fireBeforeUnload): the page is asked, staying keeps the browser open",
                    waitFor(() -> asked.get() == 1, 5000) && browser.isAlive());
            Thread.sleep(300);
            browser.close(CloseOptions.newBuilder().build());
            check("close(CloseOptions without fireBeforeUnload): closed, beforeunload not asked again", !browser.isAlive() && asked.get() == 1);
        } finally {
            browser.close();
        }

        // close(): no beforeunload, the host goes away
        Browser second = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(400, 300).build());
        AtomicInteger secondAsked = new AtomicInteger();
        second.set(BeforeUnloadCallback.class, (params, action) -> { secondAsked.incrementAndGet(); action.stay(); });
        second.navigation().loadUrlAndWait(base + "/unload");
        browser = second;
        browser.focus();
        mouse(40, 20, MouseButton.LEFT);
        Thread.sleep(300);
        long pid = second.hostProcessId();
        second.close();
        check("close(): closes without beforeunload, the host process exits", !second.isAlive() && secondAsked.get() == 0
                && waitFor(() -> ProcessHandle.of(pid).map(h -> !h.isAlive()).orElse(true), 10000));
        server.stop(0);
        System.out.println("RESULT passed=" + checks + " failed=0");
    }

    /** Spell checking requires patched CEF; on official CEF the host reports "The current engine does not support this capability", so skip dependent checks. */
    private static boolean spellCheckReady(Browser browser) throws Exception {
        try {
            browser.spellChecker().enableAsync().get(5, TimeUnit.SECONDS);
            browser.spellChecker().addLanguage(Language.ENGLISH_US).get(5, TimeUnit.SECONDS);
            browser.spellChecker().customDictionary().remove("sentense").get(5, TimeUnit.SECONDS);
            return true;
        } catch (java.util.concurrent.ExecutionException e) {
            if (!String.valueOf(e.getCause() == null ? null : e.getCause().getMessage()).contains("The current engine does not support this capability")) throw e;
            System.out.println("SKIP spell-check checks: this engine has no spell-check API (needs the patched CEF)");
            return false;
        }
    }

    /**
     * Linux checks spelling with Hunspell, whose dictionary is downloaded after spell checking is turned on; a page
     * loaded before it arrives stays unmarked even once it is there. Reload a probe page until a right click on its
     * misspelled word reports it (macOS and Windows use the system checker and pass the first time). About a minute at most.
     */
    private static void waitForSpellCheck() throws Exception {
        List<BrowserEvent> seen = new CopyOnWriteArrayList<>();
        java.util.function.Consumer<BrowserEvent> listener = seen::add;
        browser.addListener(listener);
        try {
            for (int load = 0; load < 15; load++) {
                browser.navigation().loadUrlAndWait("data:text/html,<div id=probe contenteditable spellcheck=true"
                        + " style='font-size:20px'><span id=start>This</span> <span id=word>sentense</span> here</div>");
                browser.focus();
                String[] xy = String.valueOf((Object) browser.mainFrame().orElseThrow().executeJavaScript(
                        "['start','word'].map(function(id){var r=document.getElementById(id).getBoundingClientRect();"
                                + "return Math.round(r.left+r.width/2)+','+Math.round(r.top+r.height/2);}).join(',')")).split(",");
                // Left click the correct word to focus the box, then right click the misspelled one once a second (checking
                // a fresh page takes a moment). The misspelled word is not the last one: Chromium leaves that unmarked.
                for (int click = 0; click < 4; click++) {
                    MouseButton button = click == 0 ? MouseButton.LEFT : MouseButton.RIGHT;
                    int x = Integer.parseInt(xy[click == 0 ? 0 : 2]), y = Integer.parseInt(xy[click == 0 ? 1 : 3]);
                    if (button == MouseButton.RIGHT) {
                        Thread.sleep(1000);
                        seen.clear();
                    }
                    browser.sendMouseMove(x, y, 0).get(5, TimeUnit.SECONDS);
                    browser.sendMousePress(x, y, button, 1, 0).get(5, TimeUnit.SECONDS);
                    Thread.sleep(60);
                    browser.sendMouseRelease(x, y, button, 1, 0).get(5, TimeUnit.SECONDS);
                    if (button == MouseButton.LEFT) continue;
                    for (int w = 0; w < 40 && seen.stream().noneMatch(e -> e instanceof BrowserEvent.ContextMenuRequested); w++) Thread.sleep(50);
                    if (seen.stream().filter(e -> e instanceof BrowserEvent.ContextMenuRequested)
                            .anyMatch(e -> !((BrowserEvent.ContextMenuRequested) e).params().misspelledWord().isEmpty())) {
                        if (load > 0) System.out.println("OBSERVED spell checking ready after " + load + " probe reloads");
                        return;
                    }
                }
            }
            System.out.println("OBSERVED spell checking still not ready after 15 probe loads");
        } finally {
            browser.removeListener(listener);
        }
    }
}
