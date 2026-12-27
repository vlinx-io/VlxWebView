package io.vlinx.webview.integration;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.frame.Frame;
import io.vlinx.webview.js.JsAccessible;
import io.vlinx.webview.js.JsAccessibleTypes;
import io.vlinx.webview.js.JsObject;
import io.vlinx.webview.js.NotSupportedTypeException;
import io.vlinx.webview.js.TypeNotPublicException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** JsAccessibleTypes registration rules and their real effect on what a page may receive. */
public final class JsAccessibleTypesAcceptance {
    private static int checks;

    public static class Plain { public String hello() { return "hi"; } }
    public interface Api { String name(); }
    public static class Other { public int value() { return 1; } }
    public enum Mode { A }
    public @interface Marker { }
    static class Hidden { }
    @JsAccessible public static class Annotated { public String a() { return "a"; } }

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static boolean throwsType(Class<? extends Throwable> type, Runnable action) {
        try { action.run(); return false; }
        catch (RuntimeException e) { return type.isInstance(e); }
    }

    public static void main(String[] args) throws Exception {
        check("not accessible before registration", !JsAccessibleTypes.isAccessible(Plain.class));
        JsAccessibleTypes.makeAccessible(Plain.class, Api.class);
        check("public class registered", JsAccessibleTypes.isAccessible(Plain.class));
        check("public interface registered", JsAccessibleTypes.isAccessible(Api.class));
        check("enum -> NotSupportedTypeException", throwsType(NotSupportedTypeException.class,
                () -> JsAccessibleTypes.makeAccessible(Mode.class)));
        check("annotation -> NotSupportedTypeException", throwsType(NotSupportedTypeException.class,
                () -> JsAccessibleTypes.makeAccessible(Marker.class)));
        check("non-public class -> TypeNotPublicException", throwsType(TypeNotPublicException.class,
                () -> JsAccessibleTypes.makeAccessible(Hidden.class)));
        check("a rejected type registers nothing from the same call", throwsType(TypeNotPublicException.class,
                () -> JsAccessibleTypes.makeAccessible(Other.class, Hidden.class)) && !JsAccessibleTypes.isAccessible(Other.class));
        check("annotation-granted access is not reported as registered", !JsAccessibleTypes.isAccessible(Annotated.class));
        JsAccessibleTypes.makeInaccessible(Api.class);
        check("makeInaccessible removes", !JsAccessibleTypes.isAccessible(Api.class) && JsAccessibleTypes.isAccessible(Plain.class));
        JsAccessibleTypes.makeInaccessible(Other.class);
        check("makeInaccessible of an unregistered type does nothing", !JsAccessibleTypes.isAccessible(Other.class));

        Path page = Files.createDirectories(Path.of(System.getProperty("user.home"), "Temp", "vlx-webview-js-accessible"))
                .resolve("page.html");
        Files.writeString(page, "<!doctype html><title>accessible</title>");
        CompletableFuture<Void> loaded = new CompletableFuture<>();
        Browser browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url(page.toUri().toString()).size(300, 200)
                .listener(event -> { if (event instanceof BrowserEvent.LoadFinished) loaded.complete(null); })
                .build());
        try {
            loaded.get(30, TimeUnit.SECONDS);
            Frame frame = browser.mainFrame().orElseThrow();
            JsObject window = browser.window().get(10, TimeUnit.SECONDS);
            check("unregistered type cannot be passed to the page", throwsType(IllegalArgumentException.class,
                    () -> window.putProperty("other", new Other())));
            check("registered type becomes a page proxy", window.putProperty("plain", new Plain())
                    && Boolean.TRUE.equals(frame.executeJavaScriptAsync("typeof plain.hello === 'function'").get(10, TimeUnit.SECONDS)));
            JsAccessibleTypes.makeInaccessible(Plain.class);
            check("after makeInaccessible the type is rejected again", throwsType(IllegalArgumentException.class,
                    () -> window.putProperty("plain2", new Plain())));
            check("annotated type is still accepted", window.putProperty("annotated", new Annotated()));
        } finally {
            browser.close();
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
