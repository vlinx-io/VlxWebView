package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.KeyEventKind;
import io.vlinx.webview.MouseButton;
import io.vlinx.webview.card.CreditCard;
import io.vlinx.webview.card.CreditCardNetwork;
import io.vlinx.webview.user.Address;
import io.vlinx.webview.user.UserDataProfile;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Month;
import java.time.YearMonth;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/** Address / UserDataProfile / CreditCard values and the UserDataProfiles / CreditCards stores against the engine. */
public final class AutofillDataAcceptance {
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

    private static String message(Runnable action) {
        try { action.run(); return ""; } catch (RuntimeException e) { return String.valueOf(e.getMessage()); }
    }

    private static boolean waitFor(java.util.function.BooleanSupplier condition, int millis) throws InterruptedException {
        for (int i = 0; i < millis / 50; i++) {
            if (condition.getAsBoolean()) return true;
            Thread.sleep(50);
        }
        return condition.getAsBoolean();
    }

    private static void click(int x, int y) throws Exception {
        browser.sendMouseMove(x, y, 0).get(5, TimeUnit.SECONDS);
        browser.sendMousePress(x, y, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
        Thread.sleep(60);
        browser.sendMouseRelease(x, y, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
    }

    private static void type(char c, int windowsKeyCode, int nativeKeyCode) throws Exception {
        browser.sendKey(KeyEventKind.RAW_KEY_DOWN, windowsKeyCode, nativeKeyCode, 0, (char) 0, (char) 0).get(5, TimeUnit.SECONDS);
        browser.sendKey(KeyEventKind.CHAR, windowsKeyCode, nativeKeyCode, 0, c, c).get(5, TimeUnit.SECONDS);
        browser.sendKey(KeyEventKind.KEY_UP, windowsKeyCode, nativeKeyCode, 0, (char) 0, (char) 0).get(5, TimeUnit.SECONDS);
    }

    /** Load a form, click its first field, type one character, and return the suggestions shown (empty if none). */
    private static List<String> suggest(String url, List<BrowserEvent.AutofillSuggestionsShown> shown, char c, int vk, int nk) throws Exception {
        browser.navigation().loadUrlAndWait(url);
        browser.focus();
        click(60, 12);
        Thread.sleep(300);
        shown.clear();
        type(c, vk, nk);
        waitFor(() -> !shown.isEmpty(), 4000);
        return shown.isEmpty() ? List.of() : shown.get(0).suggestions().stream().map(s -> s.text() + "|" + s.label()).toList();
    }

    public static void main(String[] args) throws Exception {
        // ---- values
        check("Address.newBuilder null -> NPE", throwsType(NullPointerException.class, () -> Address.newBuilder(null)));
        String bad = message(() -> Address.newBuilder("USA"));
        check("Address.newBuilder needs exactly 2 characters", bad.equals("The country code must have 2 letters."));
        Address address = Address.newBuilder("US").streetAddress("1600 Amphitheatre Parkway").city("Mountain View")
                .dependentLocality("Shoreline").state("CA").zipCode("94043").build();
        check("Address getters", address.streetAddress().equals("1600 Amphitheatre Parkway") && address.city().equals("Mountain View")
                && address.dependentLocality().equals("Shoreline") && address.state().equals("CA") && address.zip().equals("94043")
                && address.countryCode().equals("US"));
        check("Address.Builder setters reject null", throwsType(NullPointerException.class, () -> Address.newBuilder("US").city(null))
                && throwsType(NullPointerException.class, () -> Address.newBuilder("US").zipCode(null)));
        check("UserDataProfile.newBuilder null -> NPE", throwsType(NullPointerException.class, () -> UserDataProfile.newBuilder(null)));
        UserDataProfile profile = UserDataProfile.newBuilder(address).fullName("John Smith").email("john@example.com")
                .phoneNumber("6505550101").company("Example Inc").build();
        check("UserDataProfile getters", profile.fullName().equals("John Smith") && profile.email().equals("john@example.com")
                && profile.phoneNumber().equals("6505550101") && profile.companyName().equals("Example Inc") && profile.address().equals(address));
        check("UserDataProfile.Builder setters reject null", throwsType(NullPointerException.class, () -> UserDataProfile.newBuilder(address).email(null)));
        check("CreditCard.newBuilder: digits only", message(() -> CreditCard.newBuilder("4111 1111", YearMonth.of(2030, 6)))
                .equals("The card number should consist solely of digits."));
        check("CreditCard.newBuilder null -> NPE", throwsType(NullPointerException.class, () -> CreditCard.newBuilder(null, YearMonth.of(2030, 6)))
                && throwsType(NullPointerException.class, () -> CreditCard.newBuilder("4111", null)));
        CreditCard card = CreditCard.newBuilder("4111111111111111", YearMonth.of(2030, 6)).cardholder("John Smith").build();
        check("CreditCard getters on a new card", card.number().equals("4111111111111111") && card.cardholder().equals("John Smith")
                && card.expirationMonth() == Month.JUNE && card.expirationYear() == 2030 && card.network() == CreditCardNetwork.UNKNOWN);
        check("CreditCard.Builder.cardholder rejects null", throwsType(NullPointerException.class,
                () -> CreditCard.newBuilder("4111", YearMonth.of(2030, 6)).cardholder(null)));

        // ---- stores against the engine
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String body = exchange.getRequestURI().getPath().startsWith("/card")
                    ? "<!doctype html><form><input id=ccnum autocomplete=cc-number><input id=ccname autocomplete=cc-name>"
                            + "<input id=ccexp autocomplete=cc-exp></form>"
                    : "<!doctype html><form><input id=name autocomplete=name><input id=email autocomplete=email>"
                            + "<input id=street autocomplete=street-address><input id=city autocomplete=address-level2>"
                            + "<input id=zip autocomplete=postal-code></form>";
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(400, 300).build());
        try {
            browser.autofillSuggestions().enable().get(5, TimeUnit.SECONDS);
            List<BrowserEvent.AutofillSuggestionsShown> shown = new CopyOnWriteArrayList<>();
            browser.addListener(e -> { if (e instanceof BrowserEvent.AutofillSuggestionsShown s) shown.add(s); });
            var profiles = browser.userDataProfiles();
            var cards = browser.creditCards();
            profiles.clear();
            cards.clear();
            check("clear(): both stores empty", profiles.all().isEmpty() && cards.all().isEmpty());

            profiles.add(profile);
            List<UserDataProfile> stored = profiles.all();
            System.out.println("OBSERVED stored profiles " + stored);
            check("UserDataProfiles.add / all: the engine keeps the profile", stored.size() == 1 && !stored.get(0).guid().isEmpty()
                    && stored.get(0).fullName().equals("John Smith") && stored.get(0).email().equals("john@example.com")
                    && stored.get(0).address().city().equals("Mountain View") && stored.get(0).address().zip().equals("94043"));
            List<String> nameSuggestions = suggest(base + "/form1", shown, 'J', 0x4A, 38);
            System.out.println("OBSERVED name suggestions " + nameSuggestions);
            check("the stored profile is suggested in a name field", nameSuggestions.stream().anyMatch(s -> s.startsWith("John Smith")));
            profiles.remove(stored.get(0));
            check("UserDataProfiles.remove: gone from the store on return", profiles.all().isEmpty());
            check("removed profile is no longer suggested", suggest(base + "/form2", shown, 'J', 0x4A, 38).stream().noneMatch(s -> s.startsWith("John Smith")));
            check("UserDataProfiles.add(null) -> NPE", throwsType(NullPointerException.class, () -> profiles.add(null)));

            cards.add(card);
            List<CreditCard> storedCards = cards.all();
            System.out.println("OBSERVED stored cards " + storedCards.stream().map(c -> c.network() + " " + c.cardholder() + " " + c.expiration()).toList());
            check("CreditCards.add / all: the engine keeps the card and recognizes the network", storedCards.size() == 1
                    && storedCards.get(0).network() == CreditCardNetwork.VISA && storedCards.get(0).number().equals("4111111111111111")
                    && storedCards.get(0).cardholder().equals("John Smith") && storedCards.get(0).expiration().equals(YearMonth.of(2030, 6)));
            // Chromium offers stored cards only on a trusted HTTPS connection; a local test server cannot provide one
            // without installing a root certificate, so the card side is checked through the engine's own store above.
            cards.remove(storedCards.get(0));
            check("CreditCards.remove: gone from the store on return", cards.all().isEmpty());
            profiles.add(profile);
            cards.add(card);
            profiles.clear();
            cards.clear();
            check("add then clear right away: empty on return (writes are visible before the calls return)", profiles.all().isEmpty() && cards.all().isEmpty());
        } finally {
            browser.close();
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
