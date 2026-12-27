package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.MouseButton;
import io.vlinx.webview.browser.callback.ShowContextMenuCallback;
import io.vlinx.webview.media.MediaType;
import io.vlinx.webview.menu.ContextMenuContentType;
import io.vlinx.webview.menu.MenuChoice;
import io.vlinx.webview.spellcheck.Language;
import io.vlinx.webview.ui.Point;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;

/** ShowContextMenuCallback against real right clicks on a local page: link, image, selection, iframe, misspelled word. */
public final class ContextMenuCallbackAcceptance {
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

    private static void rightClick(int x, int y) throws Exception {
        browser.sendMouseMove(x, y, 0).get(5, TimeUnit.SECONDS);
        browser.sendMousePress(x, y, MouseButton.RIGHT, 1, 0).get(5, TimeUnit.SECONDS);
        Thread.sleep(60);
        browser.sendMouseRelease(x, y, MouseButton.RIGHT, 1, 0).get(5, TimeUnit.SECONDS);
    }

    private static void click(int x, int y) throws Exception {
        browser.sendMouseMove(x, y, 0).get(5, TimeUnit.SECONDS);
        browser.sendMousePress(x, y, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
        Thread.sleep(60);
        browser.sendMouseRelease(x, y, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
    }

    private static int[] center(String id) {
        Object value = browser.mainFrame().orElseThrow().executeJavaScript(
                "(function(){var r=document.getElementById('" + id + "').getBoundingClientRect();"
                        + "return Math.round(r.left+r.width/2)+','+Math.round(r.top+r.height/2);})()");
        String[] parts = String.valueOf(value).split(",");
        return new int[]{Integer.parseInt(parts[0]), Integer.parseInt(parts[1])};
    }

    /** Right click at x,y until the callback is asked (the first click right after a load is sometimes lost). */
    private static ShowContextMenuCallback.Params ask(List<ShowContextMenuCallback.Params> asked, int x, int y) throws Exception {
        for (int attempt = 0; attempt < 3; attempt++) {
            asked.clear();
            rightClick(x, y);
            if (waitFor(() -> !asked.isEmpty(), 3000)) return asked.get(0);
        }
        return null;
    }

    public static void main(String[] args) throws Exception {
        BufferedImage image = new BufferedImage(40, 40, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageIO.write(image, "png", png);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            byte[] body;
            String type = "text/html; charset=utf-8";
            if (path.equals("/img.png")) {
                body = png.toByteArray();
                type = "image/png";
            } else if (path.equals("/inner")) {
                body = "<!doctype html><body style='margin:0'><p id=in style='margin:0;font-size:20px'>inner text</p>".getBytes(StandardCharsets.UTF_8);
            } else {
                body = ("<!doctype html><body style='margin:0'>"
                        + "<a id=lnk href='/target' style='position:absolute;left:10px;top:10px;font-size:20px'>link text</a>"
                        + "<img id=img src='/img.png' style='position:absolute;left:10px;top:60px;width:40px;height:40px'>"
                        + "<p id=sel style='position:absolute;left:10px;top:120px;margin:0;font-size:20px'>select me</p>"
                        + "<div id=box contenteditable spellcheck=true style='position:absolute;left:150px;top:10px;width:220px;height:60px;font-size:20px'>"
                        + "This <span id=bad>sentense</span> here</div>"
                        + "<iframe id=frm src='/inner' style='position:absolute;left:150px;top:150px;width:200px;height:100px;border:0'></iframe>")
                        .getBytes(StandardCharsets.UTF_8);
            }
            exchange.getResponseHeaders().add("Content-Type", type);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(400, 300).build());
        try {
            check("Action.select(null) -> NPE", throwsType(NullPointerException.class,
                    () -> new ShowContextMenuCallback.Action(i -> {}).select(null)));
            if (spellCheckReady(browser)) waitForSpellCheck();
            browser.navigation().loadUrlAndWait(base + "/page");
            Thread.sleep(500);

            // A toolkit-style default menu handler: the callback must replace it.
            AtomicInteger defaultAsked = new AtomicInteger();
            browser.contextMenu().registerDefaultHandler(new Object(), request -> {
                defaultAsked.incrementAndGet();
                return CompletableFuture.completedFuture(MenuChoice.cancel());
            }).ready().get(5, TimeUnit.SECONDS);
            List<BrowserEvent> events = new CopyOnWriteArrayList<>();
            browser.addListener(events::add);

            List<ShowContextMenuCallback.Params> asked = new CopyOnWriteArrayList<>();
            browser.set(ShowContextMenuCallback.class, (params, action) -> { asked.add(params); action.close(); });

            int[] link = center("lnk");
            ShowContextMenuCallback.Params p = ask(asked, link[0], link[1]);
            System.out.println("OBSERVED link location=" + (p == null ? "-" : p.location() + " inFrame=" + p.locationInFrame()
                    + " frameUrl='" + p.frameUrl() + "' selected='" + p.selectedText() + "' charset=" + p.frameCharset() + " types=" + p.contentTypes() + " media=" + p.mediaType()));
            check("asked on a right click", p != null);
            check("Params.browser", p.browser() == browser);
            check("Params.linkUrl / linkText", p.linkUrl().equals(base + "/target") && p.linkText().equals("link text"));
            check("Params.pageUrl", p.pageUrl().equals(base + "/page"));
            check("Params.location is where the click was", p.location().equals(Point.of(link[0], link[1])));
            check("Params.locationInFrame in the main frame equals location", p.locationInFrame().equals(p.location()));
            check("Params.isMainFrame and frame() is the main frame", p.isMainFrame()
                    && p.frame().isPresent() && p.frame().get().isMain());
            check("Params.frameCharset", p.frameCharset().equalsIgnoreCase("UTF-8"));
            check("Params.mediaType NONE and srcUrl empty on a link", p.mediaType() == MediaType.NONE && p.srcUrl().isEmpty());
            System.out.println("OBSERVED link selectedText '" + p.selectedText() + "' (macOS selects the word under a right click)");
            check("Params.extensionMenuItems empty", p.extensionMenuItems().isEmpty());
            check("Params.contentTypes has PAGE and LINK, no FRAME in the main frame", p.contentTypes().contains(ContextMenuContentType.PAGE)
                    && p.contentTypes().contains(ContextMenuContentType.LINK) && !p.contentTypes().contains(ContextMenuContentType.FRAME));
            check("Params.frameUrl in the main frame is the page URL", p.frameUrl().equals(base + "/page"));
            check("Params.spellCheckMenu empty off a misspelled word", p.spellCheckMenu().misspelledWord().isEmpty()
                    && p.spellCheckMenu().dictionarySuggestions().isEmpty());
            check("the toolkit default menu handler is not asked while the callback is set", defaultAsked.get() == 0);
            check("the ContextMenuRequested event still fires", events.stream().anyMatch(e -> e instanceof BrowserEvent.ContextMenuRequested));

            int[] img = center("img");
            ShowContextMenuCallback.Params pi = ask(asked, img[0], img[1]);
            System.out.println("OBSERVED image " + (pi == null ? "-" : pi.mediaType() + " " + pi.srcUrl() + " " + pi.contentTypes()));
            check("image: mediaType IMAGE, srcUrl, MEDIA_IMAGE", pi != null && pi.mediaType() == MediaType.IMAGE
                    && pi.srcUrl().equals(base + "/img.png") && pi.contentTypes().contains(ContextMenuContentType.MEDIA_IMAGE));

            browser.mainFrame().orElseThrow().executeJavaScript(
                    "getSelection().selectAllChildren(document.getElementById('sel')); true");
            int[] sel = center("sel");
            ShowContextMenuCallback.Params ps = ask(asked, sel[0], sel[1]);
            System.out.println("OBSERVED selection '" + (ps == null ? "-" : ps.selectedText() + "' " + ps.contentTypes()));
            check("selection: selectedText", ps != null && ps.selectedText().equals("select me"));

            int[] frame = center("frm");
            ShowContextMenuCallback.Params pf = ask(asked, frame[0] - 80, frame[1] - 35);
            System.out.println("OBSERVED iframe " + (pf == null ? "-" : "main=" + pf.isMainFrame() + " frameUrl=" + pf.frameUrl()
                    + " pageUrl=" + pf.pageUrl() + " frame=" + pf.frame().map(f -> f.isMain()).orElse(null) + " types=" + pf.contentTypes()));
            check("iframe: isMainFrame false, frame() is the child, frameUrl is its URL", pf != null && !pf.isMainFrame()
                    && pf.frame().isPresent() && !pf.frame().get().isMain() && pf.frameUrl().equals(base + "/inner")
                    && pf.pageUrl().equals(base + "/page"));

            // Throwing callback counts as close; the next right click is asked again.
            AtomicInteger thrown = new AtomicInteger();
            browser.set(ShowContextMenuCallback.class, (params, action) -> { thrown.incrementAndGet(); throw new IllegalStateException("boom"); });
            rightClick(link[0], link[1]);
            waitFor(() -> thrown.get() == 1, 3000);
            rightClick(link[0], link[1]);
            check("callback throwing -> closed, the next right click asks again", waitFor(() -> thrown.get() == 2, 3000));

            // Misspelled word.
            browser.set(ShowContextMenuCallback.class, (params, action) -> { asked.add(params); action.close(); });
            if (spellCheckReady(browser)) {
                int[] box = center("box");
                click(box[0], box[1]);
                int[] bad = center("bad");
                ShowContextMenuCallback.Params pw = null;
                for (int i = 0; i < 15 && (pw == null || pw.spellCheckMenu().misspelledWord().isEmpty()); i++) {
                    Thread.sleep(1000);
                    pw = ask(asked, bad[0], bad[1]);
                }
                System.out.println("OBSERVED spell '" + (pw == null ? "-" : pw.spellCheckMenu().misspelledWord() + "' suggestions="
                        + pw.spellCheckMenu().dictionarySuggestions() + " add='" + pw.spellCheckMenu().addToDictionaryMenuItemText() + "' types=" + pw.contentTypes()));
                check("spellCheckMenu.misspelledWord", pw != null && pw.spellCheckMenu().misspelledWord().equals("sentense"));
                // Chromium's own menu text: title case on macOS (use_titlecase), sentence case elsewhere
                String addText = System.getProperty("os.name").startsWith("Mac") ? "Add to Dictionary" : "Add to dictionary";
                check("spellCheckMenu.addToDictionaryMenuItemText is the display text", pw.spellCheckMenu().addToDictionaryMenuItemText().equals(addText));
                check("editable: contentTypes has EDITABLE", pw.contentTypes().contains(ContextMenuContentType.EDITABLE));
            }

            browser.remove(ShowContextMenuCallback.class);
            asked.clear();
            int before = defaultAsked.get();
            rightClick(link[0], link[1]);
            check("after remove: the default handler is asked again, the callback is not",
                    waitFor(() -> defaultAsked.get() > before, 3000) && asked.isEmpty());
        } finally {
            browser.close();
            server.stop(0);
        }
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
