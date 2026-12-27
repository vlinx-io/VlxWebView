package io.vlinx.webview.integration;

import io.vlinx.webview.*;
import io.vlinx.webview.js.JsObject;
import io.vlinx.webview.js.JsPromise;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

/** Internal CEF control-plane integration test; does not open toolkit windows and is not evidence for real UI, peripherals, or cross-platform support. */
public final class CoreSemanticAcceptance {
    private static int passed;
    private static void check(String scenario, boolean success) {
        if (!success) throw new AssertionError(scenario);
        passed++;
        System.out.println("PASS " + scenario);
    }
    private static JsPromise promise(Browser browser, String expression) throws Exception {
        return (JsPromise) browser.executeJavaScript(expression).get(10, TimeUnit.SECONDS);
    }
    private static CompletableFuture<Object> fulfilled(JsPromise promise) {
        CompletableFuture<Object> result = new CompletableFuture<>();
        promise.then(values -> { result.complete(values[0]); return null; },
                values -> { result.completeExceptionally(new AssertionError("Unexpected rejection: " + values[0])); return null; });
        return result;
    }
    private static CompletableFuture<Object> rejected(JsPromise promise) {
        CompletableFuture<Object> result = new CompletableFuture<>();
        promise.then(values -> { result.completeExceptionally(new AssertionError("Unexpected fulfillment")); return null; },
                values -> { result.complete(values[0]); return null; });
        return result;
    }
    private static Object get(CompletableFuture<Object> result) throws Exception { return result.get(10, TimeUnit.SECONDS); }
    private static String errorText(Object value) {
        return value instanceof JsObject object ? String.valueOf(object.property("message").orElse(value))
                : String.valueOf(value);
    }
    private static String failure(CompletableFuture<?> result) throws Exception {
        try { result.get(10, TimeUnit.SECONDS); throw new AssertionError("Expected failure"); }
        catch (ExecutionException error) { return String.valueOf(error.getCause().getMessage()); }
    }

    public static void main(String[] args) throws Exception {
        Path work = Files.createTempDirectory("vlx-core-semantics-");
        Path fast = work.resolve("fast.html");
        Path slow = work.resolve("slow.html");
        Files.writeString(fast, "<!doctype html><meta charset='utf-8'><title>Core semantics</title><p id='value'>ready</p>");
        Files.writeString(slow, "<!doctype html><script>let started=performance.now();while(performance.now()-started<1200){}</script><p>slow</p>");
        List<BrowserEvent> events = new CopyOnWriteArrayList<>();
        CompletableFuture<Void> initial = new CompletableFuture<>();
        CompletableFuture<io.vlinx.webview.frame.Frame> childLoaded = new CompletableFuture<>();
        Browser browser = Browser.launch(BrowserOptions.builder().url(fast.toUri().toString())
                .listener(e -> {
                    events.add(e);
                    if (e instanceof BrowserEvent.LoadFinished) initial.complete(null);
                    if (e instanceof BrowserEvent.FrameLoadFinished f && !f.frame().isMainFrame()
                            && f.url().startsWith("data:text/html,")) childLoaded.complete(f.frame());
                }).build());
        try {
            initial.get(30, TimeUnit.SECONDS);
            check("then return value fulfills derived Promise", ((Number) get(fulfilled(promise(browser, "Promise.resolve(4)")
                    .then(values -> ((Number) values[0]).intValue() + 3)))).intValue() == 7);
            check("catch return value recovers rejected chain", "recovered".equals(get(fulfilled(promise(browser, "Promise.reject('original')")
                    .catchError(values -> "recovered")))));
            check("Java exception rejects derived Promise", errorText(get(rejected(promise(browser, "Promise.resolve(1)")
                    .then(values -> { throw new IllegalStateException("Synthetic handler failure"); }))))
                    .contains("Synthetic handler failure"));
            JsPromise nested = promise(browser, "Promise.resolve(19)");
            check("handler returning page Promise follows assimilation rules", ((Number) get(fulfilled(promise(browser, "Promise.resolve(1)")
                    .then(values -> nested)))).intValue() == 19);
            JsObject thenable = (JsObject) browser.executeJavaScript("({then(resolve){resolve(53)}})").get(5, TimeUnit.SECONDS);
            check("handler returning thenable follows assimilation rules", ((Number) get(fulfilled(promise(browser, "Promise.resolve(1)")
                    .then(values -> thenable)))).intValue() == 53);
            CompletableFuture<Object> javaStage = new CompletableFuture<>();
            CompletableFuture<Object> asyncResult = fulfilled(promise(browser, "Promise.resolve(1)").then(values -> javaStage));
            check("derived chain stays pending while CompletionStage is incomplete", !asyncResult.isDone());
            javaStage.complete(23);
            check("CompletionStage result fulfills derived chain", ((Number) get(asyncResult)).intValue() == 23);
            check("missing rejection handler preserves original rejection reason", "kept".equals(get(rejected(promise(browser, "Promise.reject('kept')")
                    .then(values -> "unused")))));
            CompletableFuture<Integer> argumentCount = new CompletableFuture<>();
            JsPromise finallyValue = promise(browser, "Promise.resolve(31)").finallyExecute(values -> {
                argumentCount.complete(values.length); return 999;
            });
            check("finally receives no original value", argumentCount.get(10, TimeUnit.SECONDS) == 0);
            check("normal finally preserves fulfillment value", ((Number) get(fulfilled(finallyValue))).intValue() == 31);
            check("normal finally preserves rejection reason", "finally-kept".equals(get(rejected(
                    promise(browser, "Promise.reject('finally-kept')").finallyExecute(values -> 999)))));
            check("exception in finally overrides original outcome", errorText(get(rejected(promise(browser, "Promise.resolve(31)")
                    .finallyExecute(values -> { throw new IllegalArgumentException("Synthetic finally failure"); }))))
                    .contains("Synthetic finally failure"));
            CompletableFuture<Object> readInHandler = fulfilled(promise(browser, "Promise.resolve({value:41})")
                    .then(values -> ((JsObject) values[0]).property("value").orElseThrow()));
            check("event executor can synchronously read JS object without self-future deadlock", ((Number) get(readInHandler)).intValue() == 41);
            int rendererPid = browser.mainFrame().orElseThrow().renderProcess().pid();
            ProcessHandle host = ProcessHandle.of(browser.hostProcessId()).orElseThrow();
            check("real renderer PID is a descendant of host", host.descendants().anyMatch(p -> p.pid() == rendererPid));
            browser.executeJavaScript("let sub=document.createElement('iframe');sub.name='opaque';"
                    + "sub.src='data:text/html,<p id=child>child-value</p>';document.body.appendChild(sub)").get(5, TimeUnit.SECONDS);
            var child = childLoaded.get(10, TimeUnit.SECONDS);
            check("cross-origin child frame script return value uses target context", "child-value".equals(child.executeJavaScriptAsync(
                    "document.getElementById('child').textContent").get(5, TimeUnit.SECONDS)));
            JsObject childObject = (JsObject) child.executeJavaScriptAsync("({childToken:61})").get(5, TimeUnit.SECONDS);
            check("child frame object handle continues routing to original context", ((Number) childObject.property("childToken").orElseThrow()).intValue() == 61);
            check("child frame JSON parse preserves object result", ((Number) ((JsObject) child.json().parse("{\"token\":67}"))
                    .property("token").orElseThrow()).doubleValue() == 67.0);
            check("child frame empty selection is readable", !child.hasSelectionAsync().get(5, TimeUnit.SECONDS)
                    && child.selectionAsTextAsync().get(5, TimeUnit.SECONDS).isEmpty());
            int childPid = child.renderProcess().pid();
            check("child frame renderer PID is a descendant of host", host.descendants().anyMatch(p -> p.pid() == childPid));

            events.clear();
            browser.navigate(slow.toUri().toString()).get(5, TimeUnit.SECONDS);
            check("navigate command ack arrives before page load finishes", events.stream().noneMatch(e -> e instanceof BrowserEvent.LoadFinished f
                    && f.url().equals(slow.toUri().toString())));
            browser.navigateAndWait(fast.toUri().toString()).get(10, TimeUnit.SECONDS);
            check("navigateAndWait completes after main frame LoadFinished", events.stream().anyMatch(e -> e instanceof BrowserEvent.LoadFinished f
                    && f.url().equals(fast.toUri().toString())));
            browser.navigateAndWait(LoadUrlParams.newBuilder(slow.toUri().toString()).build()).get(10, TimeUnit.SECONDS);
            check("parameterized default-timeout overload waits for load completion", !browser.isLoading());
            browser.navigateAndWait(LoadUrlParams.newBuilder(fast.toUri().toString()).build(), Duration.ofSeconds(5))
                    .get(10, TimeUnit.SECONDS);
            check("parameterized explicit-timeout overload waits for target page", browser.url().equals(fast.toUri().toString()));
            browser.navigateAndWait(fast.toUri() + "#fragment", Duration.ofSeconds(3)).get(5, TimeUnit.SECONDS);
            check("same-document fragment navigation does not wait for a new LoadEnd", browser.url().endsWith("#fragment"));
            String timed = failure(browser.navigateAndWait(slow.toUri().toString(), Duration.ofMillis(60)));
            check("navigation timeout completes exceptionally without masking as success", timed.contains("timed out"));
            browser.navigateAndWait(fast.toUri().toString()).get(10, TimeUnit.SECONDS);
            CompletableFuture<Void> canceled = browser.navigateAndWait(slow.toUri().toString());
            canceled.cancel(false);
            check("canceled navigation future stays canceled", canceled.isCancelled());
            browser.navigateAndWait(fast.toUri().toString()).get(10, TimeUnit.SECONDS);
            CompletableFuture<Void> superseded = browser.navigateAndWait(slow.toUri().toString());
            browser.navigate(fast.toUri().toString()).get(5, TimeUnit.SECONDS);
            check("new navigation explicitly fails previous wait", failure(superseded).contains("superseded"));
            browser.navigateAndWait(fast.toUri().toString()).get(10, TimeUnit.SECONDS);
            JsObject stale = (JsObject) browser.executeJavaScript("({beforeNavigation:true})").get(5, TimeUnit.SECONDS);
            browser.navigateAndWait(slow.toUri().toString()).get(10, TimeUnit.SECONDS);
            check("navigation releases old JavaScript handles", stale.isClosed());
            check("navigation failure completes wait exceptionally", !failure(browser.navigateAndWait("http://127.0.0.1:1/")).isEmpty());
            check("navigation failure reports uncommitted NavigationFinished", events.stream().anyMatch(e -> e instanceof BrowserEvent.NavigationFinished f
                    && !f.committed() && f.url().equals("http://127.0.0.1:1/")));
            CompletableFuture<Void> closing = new CompletableFuture<>();
            var closeCount = new java.util.concurrent.atomic.AtomicInteger();
            browser.onClosing(() -> { closeCount.incrementAndGet(); closing.complete(null); });
            var cancelledCloseCount = new java.util.concurrent.atomic.AtomicInteger();
            AutoCloseable cancelledRegistration = browser.onClosing(cancelledCloseCount::incrementAndGet);
            cancelledRegistration.close();
            CompletableFuture<Void> duringClose = browser.navigateAndWait(slow.toUri().toString());
            browser.close();
            check("closing explicitly fails unfinished navigation", !failure(duringClose).isEmpty());
            closing.get(5, TimeUnit.SECONDS);
            browser.close();
            check("explicit close notifies exactly once", closeCount.get() == 1);
            check("registration removed before explicit close is not invoked", cancelledCloseCount.get() == 0);
            CompletableFuture<Void> late = new CompletableFuture<>();
            browser.onClosing(() -> late.complete(null));
            late.get(5, TimeUnit.SECONDS);
            check("registration after browser close still receives async notification", true);

            try (Browser terminated = Browser.launch(BrowserOptions.builder().url(fast.toUri().toString())
                    .size(320, 240).build())) {
                CompletableFuture<Void> unexpected = new CompletableFuture<>();
                var unexpectedCount = new java.util.concurrent.atomic.AtomicInteger();
                terminated.onClosing(() -> { unexpectedCount.incrementAndGet(); unexpected.complete(null); });
                ProcessHandle owned = ProcessHandle.of(terminated.hostProcessId()).orElseThrow();
                List<ProcessHandle> ownedChildren = owned.descendants().toList();
                try {
                    owned.destroyForcibly();
                    unexpected.get(5, TimeUnit.SECONDS);
                    terminated.close();
                    check("unexpected host termination and subsequent close share a single notification", unexpectedCount.get() == 1);
                } finally {
                    // Force termination only targets host descendants confirmed at launch time, never by process name matching.
                    for (ProcessHandle childProcess : ownedChildren) {
                        if (childProcess.isAlive()) childProcess.destroyForcibly();
                    }
                    long deadline = System.nanoTime() + Duration.ofSeconds(3).toNanos();
                    while (ownedChildren.stream().anyMatch(ProcessHandle::isAlive)
                            && System.nanoTime() < deadline) Thread.sleep(20);
                    System.out.println("INFO forcedHostCleanup knownChildPids="
                            + ownedChildren.stream().map(ProcessHandle::pid).toList()
                            + " remaining=" + ownedChildren.stream().filter(ProcessHandle::isAlive).count());
                }
            }
            System.out.println("RESULT passed=" + passed + " failed=0 hostPid=" + browser.hostProcessId());
        } finally {
            browser.close();
            Files.deleteIfExists(fast); Files.deleteIfExists(slow); Files.deleteIfExists(work);
        }
    }
}
