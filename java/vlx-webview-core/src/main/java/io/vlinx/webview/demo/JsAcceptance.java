package io.vlinx.webview.demo;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.DevTools;
import io.vlinx.webview.JsException;
import io.vlinx.webview.js.JsAccessibleTypes;
import io.vlinx.webview.js.JsArray;
import io.vlinx.webview.js.JsArrayBuffer;
import io.vlinx.webview.js.JsFunction;
import io.vlinx.webview.js.JsMap;
import io.vlinx.webview.js.JsObject;
import io.vlinx.webview.js.JsPromise;
import io.vlinx.webview.js.JsSet;
import io.vlinx.webview.js.JsSymbol;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * Bidirectional JavaScript bridge, DevTools endpoint, and {@code JsObject} model acceptance suite.
 *
 * <pre>
 * java -cp target/classes -Dvlxwebview.host=&lt;path to vlxhost&gt; \
 *      io.vlinx.webview.demo.JsAcceptance
 * </pre>
 *
 * Runs headlessly without opening a window. Exits with code 0 when all checks pass, or 1 if any
 * check fails.
 */
public final class JsAcceptance {

    private static final Path WORK_DIR =
            Path.of(System.getProperty("user.home"), "Temp", "vlx-webview-js-acceptance");
    private static final List<String> failures = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        Path host = BrowserOptions.defaultHostExecutable();
        if (host == null) {
            System.err.println("Host executable not found; specify via -Dvlxwebview.host=<path>");
            System.exit(2);
        }
        Files.createDirectories(WORK_DIR);
        Path firstPage = writePage("page1.html", "Page 1");
        Path secondPage = writePage("page2.html", "Page 2");

        CompletableFuture<Void> loaded = new CompletableFuture<>();
        Browser browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(host)
                .url(firstPage.toUri().toString())
                .size(1024, 768)
                .devTools(true)
                .listener(event -> {
                    if (event instanceof BrowserEvent.LoadFinished finished) {
                        System.out.println("[Event] Load finished " + finished.url());
                        loaded.complete(null);
                    }
                })
                .build());

        try {
            // Bound functions invoked from page scripts via window.vlx.<name>
            browser.bindFunction("greet", arguments -> "Hello, " + arguments.get(0));
            browser.bindFunction("add", arguments ->
                    ((Number) arguments.get(0)).doubleValue() + ((Number) arguments.get(1)).doubleValue());
            browser.bindFunction("boom", arguments -> {
                throw new IllegalStateException("Intentionally thrown from Java");
            });

            loaded.get(30, TimeUnit.SECONDS);

            checkExecute(browser);
            checkCallIntoJava(browser, "Home");
            checkAfterNavigation(browser, secondPage);
            checkDevTools(browser, host);
            checkObjectModel(browser);
        } finally {
            browser.close();
        }

        System.out.println();
        if (failures.isEmpty()) {
            System.out.println("All 5 acceptance sections passed");
            System.exit(0);
        }
        System.out.println("Failed " + failures.size() + " check(s):");
        failures.forEach(item -> System.out.println("  - " + item));
        System.exit(1);
    }

    /** 1. Execute expressions (`1 + 1`, `document.title`, primitives, objects) and throwing scripts. */
    private static void checkExecute(Browser browser) throws Exception {
        System.out.println("\n1. Execute JavaScript from Java and retrieve return values");

        Object sum = browser.executeJavaScript("1 + 1").get(10, TimeUnit.SECONDS);
        report("1 + 1 returned " + describe(sum), Double.valueOf(2).equals(sum));

        Object title = browser.executeJavaScript("document.title").get(10, TimeUnit.SECONDS);
        report("document.title returned " + describe(title), "Page 1".equals(title));

        // Verify remaining primitive types
        Object text = browser.executeJavaScript("'a' + 'b'").get(10, TimeUnit.SECONDS);
        Object flag = browser.executeJavaScript("1 > 2").get(10, TimeUnit.SECONDS);
        Object fraction = browser.executeJavaScript("1 / 4").get(10, TimeUnit.SECONDS);
        Object nothing = browser.executeJavaScript("null").get(10, TimeUnit.SECONDS);
        report("String, boolean, float, and null returned " + describe(text) + ", " + describe(flag)
                        + ", " + describe(fraction) + ", " + describe(nothing),
                "ab".equals(text) && Boolean.FALSE.equals(flag)
                        && Double.valueOf(0.25).equals(fraction) && nothing == null);

        Object object = browser.executeJavaScript("({a: 1, b: [2, 3]})").get(10, TimeUnit.SECONDS);
        boolean handleOk = object instanceof JsObject handle
                && handle.id() != 0
                && "Object".equals(handle.typeName())
                && handle.json().contains("\"b\":[2,3]");
        report("Object returned JsObject handle " + describe(object), handleOk);
        if (object instanceof JsObject handle) {
            handle.close();
            System.out.println("      Released handle " + handle.id());
        }

        String message = null;
        try {
            browser.executeJavaScript("throw new TypeError('intentionally thrown')").get(10, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            message = e.getCause() instanceof JsException ? e.getCause().getMessage() : null;
        }
        report("Throwing script surfaced JsException: " + message,
                message != null && message.contains("intentionally thrown"));
    }

    /** 2. Call Java-bound functions from page JavaScript. */
    private static void checkCallIntoJava(Browser browser, String where) throws Exception {
        System.out.println("\n2. Page JavaScript calling into Java (" + where + ")");

        Object greeted = callFromPage(browser, "window.vlx.greet('" + where + "')");
        report("greet returned " + describe(greeted), ("Hello, " + where).equals(greeted));

        // Compare numeric value rather than exact Java wrapper class: JS has a single IEEE-754
        // Number type, so integral values may round-trip back to Java as an integer wrapper.
        Object sum = callFromPage(browser, "window.vlx.add(2, 40)");
        report("add(2, 40) returned " + describe(sum),
                sum instanceof Number number && number.doubleValue() == 42.0);

        Object missing = callFromPage(browser, "window.vlx.unregisteredFunction()");
        report("Calling unregistered function is rejected: " + describe(missing),
                missing instanceof String text && text.startsWith("Rejected: ")
                        && text.contains("not registered"));

        Object thrown = callFromPage(browser, "window.vlx.boom()");
        report("Java exception rejects promise in page: " + describe(thrown),
                thrown instanceof String text && text.startsWith("Rejected: ")
                        && text.contains("Intentionally thrown from Java"));
    }

    /** 3. Verify bound bridge objects survive both same-origin and cross-site navigations. */
    private static void checkAfterNavigation(Browser browser, Path secondPage) throws Exception {
        System.out.println("\n3. Bound bridge remains available after navigation");

        navigateAndWait(browser, secondPage.toUri().toString());
        Object title = browser.executeJavaScript("document.title").get(10, TimeUnit.SECONDS);
        report("Navigated to same-origin second page, title is " + describe(title), "Page 2".equals(title));

        // The page's own inline script calls Java during load and writes the result into #out,
        // verifying that bridge injection happens prior to page script execution.
        Object rendered = browser.executeJavaScript("document.getElementById('out').textContent")
                .get(10, TimeUnit.SECONDS);
        report("Inline page script called Java during load and rendered: " + describe(rendered),
                "Hello, Page 2 self-call".equals(rendered));
        checkCallIntoJava(browser, "after navigation");

        // Cross-site navigation swaps the renderer process; registered bindings must propagate to the new renderer.
        navigateAndWait(browser, "https://example.com");
        Object crossSite = callFromPage(browser, "window.vlx.greet('after cross-site')");
        report("greet after cross-site navigation to example.com returned " + describe(crossSite),
                "Hello, after cross-site".equals(crossSite));
    }

    /** 4. Remote debugging HTTP endpoint is reachable and lists the active page target. */
    private static void checkDevTools(Browser browser, Path host) throws Exception {
        System.out.println("\n4. Developer Tools");

        DevTools devTools = browser.devToolsInfo().get(10, TimeUnit.SECONDS);
        report("Remote debugging port listening on " + devTools.port() + " at " + devTools.url(),
                devTools.enabled() && devTools.port() >= 10000);
        if (!devTools.enabled()) {
            return;
        }

        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        HttpResponse<String> response = client.send(
                HttpRequest.newBuilder(URI.create(devTools.url() + "/json/list")).build(),
                HttpResponse.BodyHandlers.ofString());
        report("GET /json/list returned " + response.statusCode() + " listing current page",
                response.statusCode() == 200 && response.body().contains("example.com"));

        // Connect to the debugging endpoint using a second Browser instance so verification does
        // not depend on whichever system browser happens to be installed on the machine.
        CompletableFuture<Void> visitorLoaded = new CompletableFuture<>();
        try (Browser visitor = Browser.launch(BrowserOptions.builder()
                .hostExecutable(host)
                .url(devTools.url() + "/json/list")
                .size(1024, 768)
                .listener(event -> {
                    if (event instanceof BrowserEvent.LoadFinished) {
                        visitorLoaded.complete(null);
                    }
                })
                .build())) {
            visitorLoaded.get(30, TimeUnit.SECONDS);
            Object text = visitor.executeJavaScript("document.body.innerText")
                    .get(10, TimeUnit.SECONDS);
            report("Browser client connected to debugging port and observed current page: " + oneLine(text),
                    text instanceof String body && body.contains("example.com"));
        }
        System.out.println("      To inspect manually, open " + devTools.url() + " in a browser");
    }

    /** 5. {@code JsObject} family: properties, arrays, functions, Promises, Maps, Sets, ArrayBuffers, Symbols, Json, and Java object proxies. */
    private static void checkObjectModel(Browser browser) throws Exception {
        System.out.println("\n5. JsObject object model");

        JsObject person = (JsObject) browser.executeJavaScript(
                "window.__p = {name: 'Alice', age: 30, greet: function (w) { return w + ', ' + this.name; },"
                + " nested: {x: 1}}; window.__p").get(10, TimeUnit.SECONDS);
        report("Object returned as JsObject with typeName " + person.typeName(), "Object".equals(person.typeName()));
        Optional<Object> name = person.property("name");
        report("property(\"name\") is " + describe(name.orElse(null)), name.isPresent() && "Alice".equals(name.get()));
        report("propertyNames is " + person.propertyNames(),
                person.ownPropertyNames().equals(List.of("name", "age", "greet", "nested")));
        report("hasProperty returns true for existing and false for missing property",
                person.hasProperty("age") && !person.hasProperty("phone"));
        person.putProperty("age", 31);
        Object ageInPage = browser.executeJavaScript("window.__p.age").get(10, TimeUnit.SECONDS);
        report("Page age updated after putProperty to " + describe(ageInPage), Double.valueOf(31).equals(ageInPage));
        Object greeting = person.call("greet", "Hello");
        report("call(\"greet\") returned " + describe(greeting), "Hello, Alice".equals(greeting));
        report("Property absent after removeProperty",
                person.removeProperty("nested") && !person.hasProperty("nested"));
        Object nestedRef = person.property("greet").orElse(null);
        report("Function property returned as JsFunction", nestedRef instanceof JsFunction);
        if (nestedRef instanceof JsFunction greet) {
            Object viaInvoke = greet.invoke(person, "Hi");
            report("JsFunction.invoke with explicit this returned " + describe(viaInvoke), "Hi, Alice".equals(viaInvoke));
            greet.close();
        }
        report("frame() points back to mainFrame", person.frame() == browser.mainFrame().orElseThrow());

        // Arrays
        JsArray array = (JsArray) browser.executeJavaScript("[1, 'b', true, {k: 2}]").get(10, TimeUnit.SECONDS);
        report("Array length is " + array.length(), array.length() == 4);
        report("get(1) is " + describe(array.get(1)), "b".equals(array.get(1)));
        array.set(0, 99);
        List<Object> list = array.toList();
        // Matches JxBrowser: JS numbers materialize as Double, and typed toList throws IllegalArgumentException on mismatch without coercion.
        report("toList after set is " + list,
                list.size() == 4 && Double.valueOf(99).equals(list.get(0)) && list.get(3) instanceof JsObject);
        ((JsObject) list.get(3)).close();
        report("toList(String.class) throws IllegalArgumentException on numeric element",
                String.valueOf(tryRun(() -> array.toList(String.class))).startsWith("IllegalArgumentException"));
        array.close();
        String closedMessage = tryRun(array::length);
        report("Using handle after close() throws ObjectClosedException: " + oneLine(closedMessage),
                closedMessage != null && closedMessage.startsWith("ObjectClosedException"));

        // Promise: resolves in page after 300 ms; Java then() callback receives the value
        JsPromise promise = (JsPromise) browser.executeJavaScript(
                "new Promise(function (r) { setTimeout(function () { r({ok: 1}); }, 300); })")
                .get(10, TimeUnit.SECONDS);
        CompletableFuture<Object> settled = new CompletableFuture<>();
        // Varargs callback: resolved fulfillment value is at arguments[0]
        JsPromise derived = promise.then(arguments -> { settled.complete(arguments[0]); return null; },
                arguments -> { settled.completeExceptionally(new RuntimeException(String.valueOf(arguments[0]))); return null; });
        Object resolved = settled.get(10, TimeUnit.SECONDS);
        report("Promise then() callback received " + describe(resolved),
                resolved instanceof JsObject ok && ok.json().equals("{\"ok\":1}"));
        report("then() returned a derived JsPromise", derived != null && derived != promise);
        JsPromise rejected = (JsPromise) browser.executeJavaScript(
                "Promise.reject(new Error('intentionally rejected'))").get(10, TimeUnit.SECONDS);
        CompletableFuture<Object> rejection = new CompletableFuture<>();
        rejected.catchError(arguments -> { rejection.complete(arguments[0]); return null; });
        Object reason = rejection.get(10, TimeUnit.SECONDS);
        report("catchError received rejection reason " + describe(reason),
                reason instanceof JsObject error && "Error".equals(error.typeName()));

        // Map / Set
        JsMap map = (JsMap) browser.executeJavaScript("new Map([['a', 1]])").get(10, TimeUnit.SECONDS);
        map.set("b", 2);
        report("Map: size=" + map.size() + ", get(a)=" + describe(map.get("a")) + ", has(b)=" + map.has("b"),
                map.size() == 2 && Double.valueOf(1).equals(map.get("a")) && map.has("b"));
        Map<Object, Object> asMap = map.toMap();
        report("toMap returned " + asMap, asMap.equals(Map.of("a", 1.0, "b", 2.0)));
        map.delete("a");
        map.clear();
        report("Map size after delete / clear is " + map.size(), map.size() == 0);
        JsSet set = (JsSet) browser.executeJavaScript("new Set(['x'])").get(10, TimeUnit.SECONDS);
        set.add("y");
        report("Set: size=" + set.size() + ", toSet=" + set.toSet(),
                set.size() == 2 && set.toSet().equals(Set.of("x", "y")) && set.has("y") && set.delete("x"));

        // ArrayBuffer: read 4 bytes from page into Java, and pass Java byte[] into page as ArrayBuffer
        JsArrayBuffer buffer = (JsArrayBuffer) browser.executeJavaScript(
                "new Uint8Array([1, 2, 3, 250]).buffer").get(10, TimeUnit.SECONDS);
        byte[] bytes = buffer.bytes();
        report("ArrayBuffer: length=" + buffer.length() + ", bytes=" + java.util.Arrays.toString(bytes),
                buffer.length() == 4 && bytes.length == 4 && (bytes[3] & 0xFF) == 250);
        person.putProperty("blob", new byte[] {7, 8});
        Object blobKind = browser.executeJavaScript(
                "Object.prototype.toString.call(window.__p.blob) + ':' + new Uint8Array(window.__p.blob)[1]")
                .get(10, TimeUnit.SECONDS);
        report("Java byte[] received in page as " + describe(blobKind), "[object ArrayBuffer]:8".equals(blobKind));

        // Symbol
        browser.executeJavaScript("window.__s = Symbol('tag'); window.__p[window.__s] = 'secret'; true")
                .get(10, TimeUnit.SECONDS);
        // Bare primitive Symbols cannot cross CEF's V8 return wrapper directly; wrap via Object(...) in JS
        JsSymbol symbol = (JsSymbol) browser.executeJavaScript("Object(window.__s)").get(10, TimeUnit.SECONDS);
        String bare = null;
        try {
            browser.executeJavaScript("window.__s").get(10, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            bare = e.getCause() == null ? null : e.getCause().getMessage();
        }
        report("Returning a bare Symbol directly is rejected with guidance: " + oneLine(bare),
                bare != null && bare.contains("Object(sym)"));
        report("Symbol description is " + symbol.description().orElse("none"),
                symbol.description().equals(Optional.of("tag")));
        report("Read property keyed by Symbol: " + describe(person.property(symbol).orElse(null)),
                person.hasProperty(symbol) && "secret".equals(person.property(symbol).orElse(null))
                        && person.ownPropertySymbols().size() == 1);

        // Json
        io.vlinx.webview.js.Json json = browser.mainFrame().orElseThrow().json();
        Object parsed = json.parse("{\"q\":[1,2]}");
        report("frame.json().parse produced page JsObject: " + describe(parsed),
                parsed instanceof JsObject object && "[1,2]".equals(((JsObject) parsed).property("q")
                        .map(v -> ((JsObject) v).json()).orElse("")));
        String stringified = json.stringify(person);
        report("stringify returned " + oneLine(stringified),
                stringified.startsWith("{\"name\":\"Alice\""));

        // Java object proxy exposed to page scripts
        browser.bindFunction("counter", arguments -> new Counter());
        JsAccessibleTypes.makeAccessible(Counter.class);
        Object viaProxy = callFromPage(browser, "window.vlx.counter().then(function (c) { return c.add(5, 7); })");
        report("Page invoked add(5, 7) on Java object proxy: " + describe(viaProxy), Double.valueOf(12).equals(viaProxy));
        Object nameViaProxy = callFromPage(browser, "window.vlx.counter().then(function (c) { return c.name(); })");
        report("Page invoked zero-arg method on proxy: " + describe(nameViaProxy), "counter".equals(nameViaProxy));
        JsAccessibleTypes.makeInaccessible(Counter.class);
        Object refused = callFromPage(browser, "window.vlx.counter().then(function () { return 'ok'; }, function (e) { return 'refused:' + e; })");
        report("Unregistered Java type cannot cross to page and is rejected: " + oneLine(refused),
                String.valueOf(refused).startsWith("refused:"));
        person.close();
    }

    /** Sample Java object exposed to page scripts via proxy. */
    public static final class Counter {
        public int add(int a, int b) {
            return a + b;
        }

        public String name() {
            return "counter";
        }
    }

    private static String tryRun(java.util.concurrent.Callable<?> action) {
        try {
            action.call();
            return null;
        } catch (Exception e) {
            return e.getClass().getSimpleName() + ": " + e.getMessage();
        }
    }

    /**
     * Invokes a Promise-returning expression inside the page and polls its settled value.
     *
     * <p>{@code executeJavaScript} returns a {@code JsPromise} handle rather than awaiting its
     * resolution directly, so the page stores the settled result on {@code window.__vlxTest}.
     */
    private static Object callFromPage(Browser browser, String expression) throws Exception {
        browser.executeJavaScript(
                "window.__vlxTest = undefined;"
                        + expression + ".then("
                        + "  function (v) { window.__vlxTest = v; },"
                        + "  function (e) { window.__vlxTest = 'Rejected: ' + e; });")
                .get(10, TimeUnit.SECONDS);

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            Object value = browser.executeJavaScript("window.__vlxTest").get(10, TimeUnit.SECONDS);
            if (value != null) {
                return value;
            }
            Thread.sleep(50);
        }
        return null;
    }

    private static void navigateAndWait(Browser browser, String url) throws Exception {
        CompletableFuture<Void> done = new CompletableFuture<>();
        var listener = new java.util.function.Consumer<BrowserEvent>() {
            @Override
            public void accept(BrowserEvent event) {
                if (event instanceof BrowserEvent.LoadFinished finished
                        && finished.url().startsWith(url.substring(0, Math.min(url.length(), 20)))) {
                    done.complete(null);
                }
            }
        };
        browser.addListener(listener);
        try {
            browser.navigate(url).get(10, TimeUnit.SECONDS);
            done.get(30, TimeUnit.SECONDS);
        } finally {
            browser.removeListener(listener);
        }
        System.out.println("      Navigated to " + url);
    }

    private static Path writePage(String name, String title) throws Exception {
        Path path = WORK_DIR.resolve(name);
        Files.writeString(path, """
                <!doctype html>
                <html lang="en"><head><meta charset="utf-8"><title>%s</title></head>
                <body><h1>%s</h1><p id="out">not called yet</p>
                <script>
                  window.vlx.greet('%s self-call').then(function (value) {
                    document.getElementById('out').textContent = value;
                  });
                </script>
                </body></html>
                """.formatted(title, title, title));
        return path;
    }

    private static String describe(Object value) {
        if (value == null) {
            return "null";
        }
        return value + " (" + value.getClass().getSimpleName() + ")";
    }

    private static String oneLine(Object value) {
        String text = String.valueOf(value).replaceAll("\\s+", " ").trim();
        return text.length() > 80 ? text.substring(0, 80) + "..." : text;
    }

    private static void report(String description, boolean passed) {
        System.out.println((passed ? "  [PASS] " : "  [FAIL] ") + description);
        if (!passed) {
            failures.add(description);
        }
    }

    private JsAcceptance() {
    }
}
