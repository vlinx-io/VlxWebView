import io.vlinx.webview.*;
import io.vlinx.webview.dialog.*;
import io.vlinx.webview.callback.HandlerRegistration;
import java.nio.file.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

/** Single-JVM synthetic page verification of the lifecycle boundary between staying on a page and accepting close. */
public final class BeforeUnloadCloseAcceptance {
    private static int checks;
    private static final CloseOptions REQUEST = CloseOptions.builder().fireBeforeUnload().build();
    private static void check(String label, boolean ok) {
        if (!ok) throw new AssertionError(label);
        checks++; System.out.println("PASS " + label);
    }
    private static void until(BooleanSupplier predicate) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < end) {
            if (predicate.getAsBoolean()) return;
            Thread.sleep(10);
        }
        throw new AssertionError("Timed out waiting for browser lifecycle");
    }
    private static Object js(Browser browser, String code) throws Exception { return browser.executeJavaScript(code).get(5, TimeUnit.SECONDS); }
    private static Browser launch(Path host, Path runtime, Path page, String id, AtomicInteger terminated) throws Exception {
        CompletableFuture<Void> loaded = new CompletableFuture<>();
        Browser browser = Browser.launch(BrowserOptions.builder().hostExecutable(host)
                .runtimeDirectory(runtime).instanceId(id).url(page.toUri().toString())
                .size(320, 200).deviceScaleFactor(1).listener(e -> {
                    if (e instanceof BrowserEvent.LoadFinished) loaded.complete(null);
                    if (e instanceof BrowserEvent.HostTerminated) terminated.incrementAndGet();
                }).build());
        try { loaded.get(15, TimeUnit.SECONDS); return browser; }
        catch (Throwable error) { browser.close(); throw error; }
    }
    private static void activate(Browser browser) throws Exception {
        int[] pixels = new int[browser.frameBuffer().width() * browser.frameBuffer().height()];
        until(() -> browser.frameBuffer().poll(pixels));
        until(() -> {
            try { return Boolean.TRUE.equals(js(browser, "document.elementFromPoint(40,40)?.tagName==='BUTTON' && clicks===0")); }
            catch (Exception error) { throw new CompletionException(error); }
        });
        System.out.println("ACTIVATION before " + js(browser, "JSON.stringify({active:navigator.userActivation.hasBeenActive,clicks,ready:document.readyState,target:document.elementFromPoint(40,40)?.tagName})"));
        browser.setFocus(true).get(5, TimeUnit.SECONDS);
        browser.sendMouseMove(40, 40, 0).get(5, TimeUnit.SECONDS);
        browser.sendMousePress(40, 40, MouseButton.LEFT, 1, EventModifiers.LEFT_BUTTON_DOWN).get(5, TimeUnit.SECONDS);
        browser.sendMouseRelease(40, 40, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
        // The ACK of SendMouseClickEvent only confirms queuing; wait until the page actually processes the click.
        try {
            until(() -> {
                try { return Boolean.TRUE.equals(js(browser, "navigator.userActivation.hasBeenActive && clicks===1")); }
                catch (Exception error) { throw new CompletionException(error); }
            });
        } finally {
            System.out.println("ACTIVATION after " + js(browser, "JSON.stringify({active:navigator.userActivation.hasBeenActive,clicks,ready:document.readyState,target:document.elementFromPoint(40,40)?.tagName})"));
        }
        check("real page sticky activation", Boolean.TRUE.equals(js(browser, "navigator.userActivation.hasBeenActive && clicks===1")));
    }
    public static void main(String[] args) throws Exception {
        if (args.length != 2) throw new IllegalArgumentException("host and fresh runtime directory required");
        Path host = Path.of(args[0]), runtime = Path.of(args[1]);
        if (Files.exists(runtime)) throw new IllegalArgumentException("runtime directory already exists");
        Files.createDirectories(runtime);
        Path page = runtime.resolve("synthetic.html");
        Files.writeString(page, "<!doctype html><meta charset='utf-8'><title>Synthetic close</title>"
                + "<style>body{margin:0}button{position:absolute;left:0;top:0;width:100px;height:100px}</style>"
                + "<button onclick='clicks++'>Activate</button><script>window.clicks=0;window.unloads=0;"
                + "window.onbeforeunload=e=>{unloads++;e.preventDefault();e.returnValue='Synthetic stay';return 'Synthetic stay';};</script>");
        AtomicInteger terminated = new AtomicInteger(), closing = new AtomicInteger();
        Browser browser = launch(host, runtime, page, "stay", terminated);
        try {
            activate(browser);
            LinkedBlockingQueue<CompletableFuture<JsDialogResponse>> requests = new LinkedBlockingQueue<>();
            AtomicInteger calls = new AtomicInteger();
            HandlerRegistration registration = browser.jsDialogs().registerDefaultHandler(new Object(), request -> {
                if (request.type() != JsDialogType.BEFORE_UNLOAD) throw new AssertionError("Unexpected dialog type");
                calls.incrementAndGet();
                CompletableFuture<JsDialogResponse> answer = new CompletableFuture<>(); requests.add(answer); return answer;
            });
            registration.ready().get(5, TimeUnit.SECONDS);
            browser.onClosing(closing::incrementAndGet);
            for (int attempt = 1; attempt <= 2; attempt++) {
                browser.close(REQUEST);
                CompletableFuture<JsDialogResponse> answer = requests.poll(5, TimeUnit.SECONDS);
                check("request " + attempt + " reaches retained default handler", answer != null && calls.get() == attempt);
                check("pending request " + attempt + " does not begin closing", browser.isAlive() && closing.get() == 0);
                answer.complete(JsDialogResponse.cancel());
                check("stay " + attempt + " preserves page script", ((Number) js(browser, "40+2")).intValue() == 42);
                check("stay " + attempt + " preserves owner and instance", browser.isAlive() && closing.get() == 0 && Files.isDirectory(browser.instanceDirectory()));
            }
            browser.close(REQUEST);
            CompletableFuture<JsDialogResponse> accepted = requests.poll(5, TimeUnit.SECONDS);
            check("third close is a fresh pending request", accepted != null && calls.get() == 3 && !accepted.isDone());
            check("third pending request keeps Browser", browser.isAlive() && closing.get() == 0);
            accepted.complete(JsDialogResponse.leave());
            until(() -> closing.get() == 1 && !Files.exists(browser.instanceDirectory()));
            check("accepted close cleans instance once", !browser.isAlive() && closing.get() == 1 && !Files.exists(browser.instanceDirectory()));
            browser.close(); browser.close(REQUEST);
            check("repeat close does not duplicate notification", closing.get() == 1);
            check("accepted close is not abnormal host termination", terminated.get() == 0);
            registration.close();
        } finally { browser.close(); }
        AtomicInteger failedHandler = new AtomicInteger(), failureClosing = new AtomicInteger(), failureTerminated = new AtomicInteger();
        Browser exceptional = launch(host, runtime, page, "exception", failureTerminated);
        try {
            activate(exceptional);
            exceptional.onClosing(failureClosing::incrementAndGet);
            exceptional.jsDialogs().setAsyncHandler(request -> {
                failedHandler.incrementAndGet(); throw new IllegalStateException("Synthetic beforeunload handler failure");
            }).get(5, TimeUnit.SECONDS);
            exceptional.close(REQUEST);
            until(() -> failureClosing.get() == 1 && !Files.exists(exceptional.instanceDirectory()));
            check("beforeunload handler exception leaves and cleans once", failedHandler.get() == 1 && failureClosing.get() == 1 && !exceptional.isAlive());
            check("exception fallback close is not abnormal termination", failureTerminated.get() == 0);
        } finally { exceptional.close(); }
        Files.delete(page);
        // Windows keeps shared-memory files in runtime/frames until Java's mappings are collected (see Browser.frameDirectory)
        boolean windows = System.getProperty("os.name").startsWith("Windows");
        if (windows && Files.isDirectory(runtime.resolve("frames"))) {
            try (var frames = Files.list(runtime.resolve("frames"))) { System.out.println("OBSERVED frames left on Windows: " + frames.count()); }
        }
        try (var entries = Files.list(runtime)) {
            check("dedicated runtime has no remaining instance",
                    entries.filter(p -> !(windows && p.getFileName().toString().equals("frames"))).findAny().isEmpty());
        }
        if (windows) {
            // the frames left above go once their mappings are collected; remove what can be removed now
            try (var tree = Files.walk(runtime)) {
                for (var path : tree.sorted(java.util.Comparator.reverseOrder()).toList()) {
                    try { Files.deleteIfExists(path); } catch (java.io.IOException stillMapped) { }
                }
            }
        } else {
            Files.delete(runtime);
        }
        System.out.println("CHECKS " + checks + " FAILURES 0");
    }
}
