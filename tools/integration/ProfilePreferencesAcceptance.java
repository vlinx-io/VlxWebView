package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.KeyEventKind;
import io.vlinx.webview.MouseButton;
import io.vlinx.webview.profile.Profile;
import io.vlinx.webview.profile.ProfilePreferences;
import io.vlinx.webview.profile.Profiles;
import io.vlinx.webview.user.Address;
import io.vlinx.webview.user.UserDataProfile;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/** ProfilePreferences in the JxBrowser shape: caret browsing and autofill checked by their effect on a page. */
public final class ProfilePreferencesAcceptance {
    private static int checks;
    private static Browser browser;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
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

    private static void click(int x, int y) throws Exception {
        browser.sendMouseMove(x, y, 0).get(5, TimeUnit.SECONDS);
        browser.sendMousePress(x, y, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
        Thread.sleep(60);
        browser.sendMouseRelease(x, y, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
    }

    private static void key(int windowsKeyCode, int nativeKeyCode, char character) throws Exception {
        browser.sendKey(KeyEventKind.RAW_KEY_DOWN, windowsKeyCode, nativeKeyCode, 0, (char) 0, (char) 0).get(5, TimeUnit.SECONDS);
        if (character != 0) browser.sendKey(KeyEventKind.CHAR, windowsKeyCode, nativeKeyCode, 0, character, character).get(5, TimeUnit.SECONDS);
        browser.sendKey(KeyEventKind.KEY_UP, windowsKeyCode, nativeKeyCode, 0, (char) 0, (char) 0).get(5, TimeUnit.SECONDS);
        Thread.sleep(80);
    }

    /** Click at the start of the paragraph and press ArrowRight three times; return the caret offsets before and after. */
    private static String arrowWalk(String path, String base) throws Exception {
        browser.navigation().loadUrlAndWait(base + path);
        browser.focus();
        click(12, 18);
        Thread.sleep(200);
        String before = js("String(getSelection().focusOffset)");
        for (int i = 0; i < 3; i++) key(0x27, 124, (char) 0);
        Thread.sleep(200);
        return before + "->" + js("String(getSelection().focusOffset)");
    }

    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String body = exchange.getRequestURI().getPath().startsWith("/form")
                    ? "<!doctype html><form><input id=name autocomplete=name><input id=email autocomplete=email>"
                            + "<input id=street autocomplete=street-address><input id=city autocomplete=address-level2>"
                            + "<input id=zip autocomplete=postal-code></form>"
                    : "<!doctype html><body style='margin:0'><p id=t style='margin:8px;font:20px monospace'>Hello caret world text</p>";
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        Path root = Path.of(System.getProperty("user.home"), "Temp", "vlxb-profile-prefs", "profiles");
        Files.createDirectories(root);
        Profile profile = Profiles.at(root).defaultProfile();
        browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(400, 300).profile(profile).build());
        try {
            ProfilePreferences prefs = profile.preferences();
            check("Profile.preferences()", prefs != null);

            // Caret browsing
            prefs.disableCaretBrowsing();
            check("disableCaretBrowsing / isCaretBrowsingEnabled false", !prefs.isCaretBrowsingEnabled());
            String off = arrowWalk("/caret-off", base);
            prefs.enableCaretBrowsing();
            String on = arrowWalk("/caret-on", base);
            System.out.println("OBSERVED caret offsets off " + off + " on " + on);
            check("enableCaretBrowsing: arrow keys move a caret through page text", prefs.isCaretBrowsingEnabled()
                    && Integer.parseInt(on.split("->")[1]) > Integer.parseInt(on.split("->")[0]));
            check("caret browsing off: arrow keys do not move the caret", off.split("->")[0].equals(off.split("->")[1]));
            prefs.disableCaretBrowsing();
            String offAgain = arrowWalk("/caret-off2", base);
            check("disableCaretBrowsing: back to no caret movement", !prefs.isCaretBrowsingEnabled()
                    && offAgain.split("->")[0].equals(offAgain.split("->")[1]));

            // Network prediction: stored preference only, no visible effect to observe
            prefs.disableNetworkPrediction();
            boolean predictionOff = !prefs.isNetworkPredictionEnabled();
            prefs.enableNetworkPrediction();
            check("network prediction preference round-trips", predictionOff && prefs.isNetworkPredictionEnabled());

            // Autofill
            browser.userDataProfiles().addAsync(UserDataProfile.builder(Address.builder("US").streetAddress("1600 Amphitheatre Parkway")
                    .city("Mountain View").state("CA").zip("94043").build()).fullName("John Smith").email("john@example.com").build())
                    .get(5, TimeUnit.SECONDS);
            Thread.sleep(800);
            browser.autofillSuggestions().enable().get(5, TimeUnit.SECONDS);
            List<BrowserEvent.AutofillSuggestionsShown> shown = new CopyOnWriteArrayList<>();
            browser.addListener(e -> { if (e instanceof BrowserEvent.AutofillSuggestionsShown s) shown.add(s); });

            prefs.disableAutofill();
            check("disableAutofill / isAutofillEnabled false", !prefs.isAutofillEnabled());
            browser.navigation().loadUrlAndWait(base + "/form1");
            browser.focus();
            click(60, 12);
            Thread.sleep(300);
            shown.clear();
            key(0x4A, 38, 'J');
            boolean offShown = waitFor(() -> !shown.isEmpty(), 2000);

            prefs.enableAutofill();
            browser.navigation().loadUrlAndWait(base + "/form2");
            browser.focus();
            click(60, 12);
            Thread.sleep(300);
            shown.clear();
            key(0x4A, 38, 'J');
            boolean onShown = waitFor(() -> !shown.isEmpty(), 4000);
            System.out.println("OBSERVED autofill suggestions off=" + offShown + " on=" + onShown
                    + (shown.isEmpty() ? "" : " " + shown.get(0).suggestions()));
            check("disableAutofill: no suggestions while typing in a name field", !offShown);
            check("enableAutofill: the stored profile is suggested", prefs.isAutofillEnabled() && onShown
                    && shown.get(0).suggestions().stream().anyMatch(s -> s.text().contains("John Smith")));
            browser.userDataProfiles().clearAsync().get(5, TimeUnit.SECONDS);
        } finally {
            browser.close();
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
