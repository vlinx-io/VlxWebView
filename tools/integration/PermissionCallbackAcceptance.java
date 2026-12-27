package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.frame.Frame;
import io.vlinx.webview.navigation.Navigation;
import io.vlinx.webview.permission.PermissionResponse;
import io.vlinx.webview.permission.PermissionType;
import io.vlinx.webview.permission.Permissions;
import io.vlinx.webview.permission.callback.RequestPermissionCallback;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Permissions as Advisable and RequestPermissionCallback on real permission requests. */
public final class PermissionCallbackAcceptance {
    private static int checks;
    private static Browser browser;
    private static final List<HttpServer> servers = new ArrayList<>();

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static Object js(String code) throws Exception {
        return browser.executeJavaScript(code).get(20, TimeUnit.SECONDS);
    }

    private static boolean waitFor(java.util.function.BooleanSupplier condition) throws InterruptedException {
        for (int i = 0; i < 160; i++) {
            if (condition.getAsBoolean()) return true;
            Thread.sleep(50);
        }
        return condition.getAsBoolean();
    }

    private static String waitForJs(String expression) throws Exception {
        for (int i = 0; i < 160; i++) {
            Object value = js(expression);
            if (value != null && !String.valueOf(value).isEmpty()) return String.valueOf(value);
            Thread.sleep(50);
        }
        return "";
    }

    /** A new origin (own port), so remembered decisions from other checks do not apply. */
    private static String origin(String host) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String query = exchange.getRequestURI().getQuery();
            String body = switch (path) {
                case "/frame" -> "<!doctype html><body style=\"margin:0\"><iframe id=f width=300 height=100 allow=\"camera *; microphone *\" src=\""
                        + query + "/media-auto\"></iframe><script>window.child='';"
                        + "addEventListener('message', e => { window.child = e.data; });</script></body>";
                case "/media-auto" -> "<!doctype html><body>child<script>navigator.mediaDevices.getUserMedia({audio:true,video:true})"
                        + ".then(s => { s.getTracks().forEach(t => t.stop()); parent.postMessage('granted', '*'); })"
                        + ".catch(e => parent.postMessage('denied:' + e.name, '*'));</script></body>";
                default -> "<!doctype html><body style=\"margin:0\">page<script>"
                        + "window.notify=''; window.media='';"
                        + "window.askNotify = () => { Notification.requestPermission().then(r => { window.notify = r; }); return 1; };"
                        + "window.askMedia = () => { window.media=''; navigator.mediaDevices.getUserMedia({audio:true,video:true})"
                        + ".then(s => { s.getTracks().forEach(t => t.stop()); window.media = 'granted'; })"
                        + ".catch(e => { window.media = 'denied:' + e.name; }); return 1; };</script></body>";
            };
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        servers.add(server);
        return "http://" + host + ":" + server.getAddress().getPort();
    }

    private static void askNotify() throws Exception {
        js("askNotify()");
    }

    public static void main(String[] args) throws Exception {
        browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(400, 300).build());
        Navigation nav = browser.navigation();
        Permissions permissions = browser.permissions();
        try {
            // Advisable contract.
            RequestPermissionCallback first = (p, tell) -> tell.deny();
            check("set returns null when nothing was registered", permissions.set(RequestPermissionCallback.class, first) == null);
            check("get returns the registered callback", permissions.get(RequestPermissionCallback.class).orElse(null) == first);
            List<RequestPermissionCallback.Params> seen = new CopyOnWriteArrayList<>();
            RequestPermissionCallback granting = (p, tell) -> { seen.add(p); tell.grant(); };
            check("set returns the previous callback", permissions.set(RequestPermissionCallback.class, granting) == first);

            // Notifications, granted.
            String a = origin("127.0.0.1");
            nav.loadUrlAndWait(a + "/page");
            askNotify();
            check("grant -> page gets granted", "granted".equals(waitForJs("window.notify")));
            RequestPermissionCallback.Params np = seen.get(0);
            System.out.println("OBSERVED notify " + np.permissionType() + " url=" + np.url() + " frame=" + np.frame());
            check("Params.permissionType is NOTIFICATIONS", seen.size() == 1 && np.permissionType() == PermissionType.NOTIFICATIONS);
            check("Params.url is the loaded page", np.url().equals(a + "/page"));
            check("Params.frame is the main frame", np.frame() != null && np.frame().equals(browser.mainFrame().orElseThrow()));

            // Notifications, denied.
            permissions.set(RequestPermissionCallback.class, (p, tell) -> tell.deny());
            nav.loadUrlAndWait(origin("127.0.0.1") + "/page");
            askNotify();
            check("deny -> page gets denied", "denied".equals(waitForJs("window.notify")));

            // Throwing callback -> deny.
            AtomicReference<Boolean> thrown = new AtomicReference<>(false);
            permissions.set(RequestPermissionCallback.class, (p, tell) -> { thrown.set(true); throw new IllegalStateException("boom"); });
            nav.loadUrlAndWait(origin("127.0.0.1") + "/page");
            askNotify();
            String thrownResult = waitForJs("window.notify");
            System.out.println("OBSERVED throwing callback called=" + thrown.get() + " page=" + thrownResult);
            check("callback throwing -> deny", thrown.get() && "denied".equals(thrownResult));

            // Answer later from another thread.
            permissions.set(RequestPermissionCallback.class, (p, tell) -> new Thread(() -> {
                try { Thread.sleep(300); } catch (InterruptedException ignored) { }
                tell.grant();
            }).start());
            nav.loadUrlAndWait(origin("127.0.0.1") + "/page");
            askNotify();
            check("answering later from another thread works", "granted".equals(waitForJs("window.notify")));

            // Media: one question per type; all granted -> stream.
            seen.clear();
            List<RequestPermissionCallback.Action> actions = new CopyOnWriteArrayList<>();
            permissions.set(RequestPermissionCallback.class, (p, tell) -> { seen.add(p); actions.add(tell); tell.grant(); });
            String media = origin("127.0.0.1");
            nav.loadUrlAndWait(media + "/page");
            js("askMedia()");
            String mediaResult = waitForJs("window.media");
            System.out.println("OBSERVED media " + mediaResult + " types=" + seen.stream().map(RequestPermissionCallback.Params::permissionType).toList());
            check("getUserMedia asks once per type (AUDIO_CAPTURE, VIDEO_CAPTURE)", seen.size() == 2
                    && seen.stream().anyMatch(p -> p.permissionType() == PermissionType.AUDIO_CAPTURE)
                    && seen.stream().anyMatch(p -> p.permissionType() == PermissionType.VIDEO_CAPTURE));
            check("both granted -> page gets the stream", "granted".equals(mediaResult));
            boolean secondAnswerRejected;
            try { actions.get(0).deny(); secondAnswerRejected = false; } catch (IllegalStateException e) { secondAnswerRejected = true; }
            check("an Action answers only once (isClosed, then IllegalStateException)", actions.get(0).isClosed() && secondAnswerRejected);

            // Media: one type denied -> whole request denied.
            permissions.set(RequestPermissionCallback.class, (p, tell) -> {
                if (p.permissionType() == PermissionType.VIDEO_CAPTURE) tell.deny(); else tell.grant();
            });
            js("askMedia()");
            String partial = waitForJs("window.media");
            System.out.println("OBSERVED partial " + partial);
            check("one type denied -> whole getUserMedia denied", partial.startsWith("denied:NotAllowedError"));

            // Cross-origin child frame asks: frame() is that child frame.
            seen.clear();
            permissions.set(RequestPermissionCallback.class, (p, tell) -> { seen.add(p); tell.grant(); });
            String child = origin("localhost");
            String parent = origin("127.0.0.1");
            nav.loadUrlAndWait(parent + "/frame?" + child);
            check("child frame request granted", "granted".equals(waitForJs("window.child")));
            Frame childFrame = seen.isEmpty() ? null : seen.get(0).frame();
            Object childUrl = childFrame == null ? null : childFrame.executeJavaScriptAsync("location.href").get(10, TimeUnit.SECONDS);
            System.out.println("OBSERVED child frame url=" + childUrl + " page url=" + seen.get(0).url());
            check("Params.frame is the requesting child frame", childFrame != null
                    && !childFrame.equals(browser.mainFrame().orElseThrow()) && String.valueOf(childUrl).startsWith(child));
            check("Params.url is still the loaded page", seen.get(0).url().startsWith(parent + "/frame"));

            // Explicit handler wins over the callback.
            AtomicReference<Boolean> callbackCalled = new AtomicReference<>(false);
            permissions.set(RequestPermissionCallback.class, (p, tell) -> { callbackCalled.set(true); tell.grant(); });
            permissions.setHandler(request -> PermissionResponse.deny()).get(5, TimeUnit.SECONDS);
            nav.loadUrlAndWait(media + "/page");
            js("askMedia()");
            check("explicit handler takes precedence", waitForJs("window.media").startsWith("denied") && !callbackCalled.get());
            permissions.setHandler(null).get(5, TimeUnit.SECONDS);
            js("askMedia()");
            check("after removing the handler the callback answers again", "granted".equals(waitForJs("window.media")) && callbackCalled.get());

            check("remove returns the removed callback", permissions.remove(RequestPermissionCallback.class) != null
                    && permissions.get(RequestPermissionCallback.class).isEmpty()
                    && permissions.remove(RequestPermissionCallback.class) == null);
            js("askMedia()");
            check("after remove the engine default applies (media denied)", waitForJs("window.media").startsWith("denied"));
        } finally {
            browser.close();
            servers.forEach(s -> s.stop(0));
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
