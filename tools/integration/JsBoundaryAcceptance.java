package io.vlinx.webview.integration;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.JavaAccessAcceptance;
import io.vlinx.webview.JsException;
import io.vlinx.webview.js.JsObject;
import io.vlinx.webview.js.JsPromise;

import java.time.Duration;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** CEF IPC property and injected invocation acceptance test on a fixed synthetic page; does not use browser automation tools. */
public final class JsBoundaryAcceptance {
    private static int checks;
    private interface Action { void run() throws Exception; }

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        checks++;
        System.out.println("PASS " + name);
    }

    private static void rejects(String name, Class<? extends Throwable> type, Action action) throws Exception {
        try { action.run(); }
        catch (Throwable error) {
            if (!type.isInstance(error)) throw new AssertionError(name, error);
            check(name, true);
            return;
        }
        throw new AssertionError(name);
    }

    private static Object evaluate(Browser browser, String source) throws Exception {
        return browser.executeJavaScript(source).get(10, TimeUnit.SECONDS);
    }

    private static Object settled(Browser browser, String source, boolean failure) throws Exception {
        try (JsPromise promise = (JsPromise) evaluate(browser, source)) {
            CompletableFuture<Object> result = new CompletableFuture<>();
            try (JsPromise chain = promise.then(values -> {
                if (failure) result.completeExceptionally(new AssertionError("Expected rejection"));
                else result.complete(values[0]);
                return null;
            }, values -> {
                if (failure) result.complete(values[0]);
                else result.completeExceptionally(new AssertionError("Unexpected rejection: " + values[0]));
                return null;
            })) {
                Object value = result.get(10, TimeUnit.SECONDS);
                if (failure && value instanceof JsObject error) {
                    try { return error.property("message").orElse(value); }
                    finally { error.close(); }
                }
                return value;
            }
        }
    }

    public static void main(String[] args) throws Exception {
        try (Browser browser = Browser.launch(BrowserOptions.builder().url("about:blank").build())) {
            browser.navigateAndWait("data:text/html,<meta charset=utf-8><title>JS boundaries</title>", Duration.ofSeconds(10))
                    .get(15, TimeUnit.SECONDS);
            try (JsObject object = (JsObject) evaluate(browser,
                    "(()=>{const o=Object.create({inherited:1});o.visible=2;Object.defineProperty(o,'hidden',{value:3});return o})()")) {
                check("ownPropertyNames includes non-enumerable and excludes prototype", Set.copyOf(object.ownPropertyNames()).equals(Set.of("visible", "hidden")));
                check("propertyNames includes enumerable prototype properties", Set.copyOf(object.propertyNames()).equals(Set.of("visible", "inherited")));
                rejects("ownPropertyNames list is unmodifiable", UnsupportedOperationException.class, () -> object.ownPropertyNames().add("extra"));
                rejects("propertyNames list is unmodifiable", UnsupportedOperationException.class, () -> object.propertyNames().clear());
                check("hasProperty includes only enumerable properties", object.hasProperty("visible") && object.hasProperty("inherited") && !object.hasProperty("hidden"));
                check("non-enumerable property is still readable", ((Number) object.property("hidden").orElseThrow()).intValue() == 3);
                check("writing to read-only property returns false", !object.putProperty("hidden", 4));
                check("failed write preserves value", ((Number) object.property("hidden").orElseThrow()).intValue() == 3);
                check("removing non-configurable property returns false", !object.removeProperty("hidden"));
                rejects("empty property name rejected", IllegalArgumentException.class, () -> object.property(""));
                rejects("blank hasProperty name rejected", IllegalArgumentException.class, () -> object.hasProperty(" "));
                rejects("empty async property name rejected", IllegalArgumentException.class, () -> object.propertyAsync(""));
                rejects("blank method name rejected", IllegalArgumentException.class, () -> object.call("\t"));
            }
            try (JsObject frozen = (JsObject) evaluate(browser, "Object.freeze({fixed:1})")) {
                check("adding property to non-extensible object returns false", !frozen.putProperty("added", 2));
            }
            try (JsObject proxy = (JsObject) evaluate(browser, "new Proxy({}, {set(){throw new Error('Synthetic setter failure')}})")) {
                rejects("throwing proxy setter is not masked as success", JsException.class, () -> proxy.putProperty("value", 1));
            }
            try (JsObject global = (JsObject) evaluate(browser, "globalThis")) {
                check("approved object can be injected into page", global.putProperty("javaChild", new JavaAccessAcceptance.Child()));
                check("real IPC override call returns expected result", "override".equals(settled(browser, "javaChild.allowed()", false)));
                check("real IPC rejects unapproved subclass method", String.valueOf(settled(browser, "javaChild.extra()", true)).contains("extra"));
                check("real IPC rejects static member", String.valueOf(settled(browser, "javaChild.staticMember()", true)).contains("staticMember"));
                check("individually approved method object can be injected", global.putProperty("javaSelected", new JavaAccessAcceptance.Selected()));
                check("real IPC individually approved method returns value", "selected".equals(settled(browser, "javaSelected.allowed()", false)));
                check("real IPC rejects unapproved sibling member", String.valueOf(settled(browser, "javaSelected.hidden()", true)).contains("hidden"));
                check("numeric object can be injected into page", global.putProperty("javaNumeric", new JavaAccessAcceptance.Numeric()));
                check("real IPC primary Number mapping takes precedence", "double".equals(settled(browser, "javaNumeric.preferred(7)", false)));
                check("real IPC rejects lossy narrowing", String.valueOf(settled(browser, "javaNumeric.integer(1.5)", true)).contains("integer"));
                check("real IPC rejects ambiguous overload", String.valueOf(settled(browser, "javaNumeric.ambiguous(7)", true)).toLowerCase(java.util.Locale.ROOT).contains("ambiguous"));
                String failure = String.valueOf(settled(browser, "javaNumeric.failure()", true));
                check("real IPC exception includes type and top Java stack frame", failure.contains("java.lang.IllegalStateException")
                        && failure.contains("JavaAccessAcceptance$Numeric.failure(JavaAccessAcceptance.java:"));
            }
        }
        System.out.println("RESULT " + checks + " PASS / 0 FAIL");
    }
}
