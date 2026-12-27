package io.vlinx.webview.demo;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.ContextMenuParams;
import io.vlinx.webview.KeyEventKind;
import io.vlinx.webview.MouseButton;
import io.vlinx.webview.card.CreditCard;
import io.vlinx.webview.card.CreditCardNetwork;
import io.vlinx.webview.extensions.Extension;
import io.vlinx.webview.password.PasswordRecord;
import io.vlinx.webview.spellcheck.Language;
import io.vlinx.webview.user.Address;
import io.vlinx.webview.user.UserDataProfile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/**
 * Acceptance verification suite for patched engine capabilities: spell checking, autofill
 * (user data profiles, credit cards, passwords, and suggestion takeover), and Chrome extensions.
 *
 * <pre>
 * java -cp target/classes -Dvlxwebview.host=&lt;path to vlxhost&gt; \
 *      io.vlinx.webview.demo.EngineAcceptance
 * </pre>
 *
 * <p>Runs headless to verify engine behavior rather than native window presentation. Exits with
 * code 0 when all checks pass, or 1 if any check fails. Checks that cannot complete due to
 * external system state are recorded as blocked (listed separately at the end without failing the
 * run).
 *
 * <p>macOS {@code <select>} popup rendering is verified in {@code PageAcceptance}, which provides
 * the frame comparison utilities.
 */
public final class EngineAcceptance {

    private static final List<String> failures = new ArrayList<>();
    private static final List<String> blocked = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        Path host = BrowserOptions.defaultHostExecutable();
        if (host == null) {
            System.err.println("Host executable not found; specify via -Dvlxwebview.host=<path>");
            System.exit(2);
        }

        try (EngineTestServer server = new EngineTestServer()) {
            System.out.println("Local server started: " + server.base());
            Browser browser = launch(host, server.url("/"));
            try {
                checkSpellCheck(browser, server);
                checkUserDataProfiles(browser, server);
                checkCreditCards(browser);
                checkPasswords(browser);
                checkAutofillSuggestion(browser, server);
                checkExtensions(browser, server);
            } catch (java.util.concurrent.ExecutionException e) {
                // Every check in this suite exercises APIs added by the custom CEF patchset.
                // When vlxhost is built against stock prebuilt CEF binaries, the very first call
                // returns this error; exit with code 3 to distinguish from a check failure.
                if (String.valueOf(e.getCause().getMessage()).contains("The current engine does not support this capability")) {
                    System.out.println("\nEngine lacks patchset; skipping acceptance suite: " + e.getCause().getMessage());
                    browser.close();
                    System.exit(3);
                }
                throw e;
            } finally {
                browser.close();
            }
        }

        System.out.println();
        if (!blocked.isEmpty()) {
            System.out.println("Blocked " + blocked.size() + " check(s) (not counted as failures; reasons logged above):");
            blocked.forEach(item -> System.out.println("  - " + item));
        }
        if (failures.isEmpty()) {
            System.out.println("All remaining checks passed");
            System.exit(0);
        }
        System.out.println("Failed " + failures.size() + " check(s):");
        failures.forEach(item -> System.out.println("  - " + item));
        System.exit(1);
    }

    // ---------------------------------------------------------------- 1. Spell Check

    private static void checkSpellCheck(Browser browser, EngineTestServer server)
            throws Exception {
        System.out.println("\n1. Spell Check");

        browser.spellChecker().enableAsync().get(5, TimeUnit.SECONDS);
        report("Spell checker reads back as enabled after enabling",
                browser.spellChecker().isEnabledAsync().get(5, TimeUnit.SECONDS));

        browser.spellChecker().addLanguage(Language.ENGLISH_US).get(5, TimeUnit.SECONDS);
        List<Language> languages = browser.spellChecker().languages().get(5, TimeUnit.SECONDS);
        System.out.println("  Current languages: " + languages);
        report("Language list contains en-US", languages.contains(Language.ENGLISH_US));

        // Custom dictionary: after adding a word, has() and words() must recognize it;
        // after removing it, neither should.
        var dictionary = browser.spellChecker().customDictionary();
        dictionary.remove("Vlxwebview").get(5, TimeUnit.SECONDS);
        boolean added = dictionary.add("Vlxwebview").get(5, TimeUnit.SECONDS);
        report("Adding a word to the custom dictionary returns true", added);
        report("has() recognizes the added word",
                dictionary.has("Vlxwebview").get(5, TimeUnit.SECONDS));
        List<String> words = dictionary.words().get(5, TimeUnit.SECONDS);
        report("words() lists the added word (total " + words.size() + ")",
                words.contains("Vlxwebview"));
        report("Adding the same word again returns false (already present)",
                !dictionary.add("Vlxwebview").get(5, TimeUnit.SECONDS));
        report("Removing the word returns true", dictionary.remove("Vlxwebview").get(5, TimeUnit.SECONDS));
        report("has() no longer recognizes the removed word",
                !dictionary.has("Vlxwebview").get(5, TimeUnit.SECONDS));

        // Misspelled word and candidate suggestions in context menu parameters.
        List<ContextMenuParams> menus = new CopyOnWriteArrayList<>();
        java.util.function.Consumer<BrowserEvent> listener = event -> {
            if (event instanceof BrowserEvent.ContextMenuRequested request) {
                menus.add(request.params());
            }
        };
        browser.addListener(listener);
        try {
            // Ensure the test misspelling is absent from dictionaries before starting.
            //
            // On macOS, addToDictionary teaches the word to the OS-wide system spell checker,
            // persisting across processes and surviving profile deletion. If a previous run left
            // it learned, the word would never be flagged as misspelled; remove() clears both
            // the profile dictionary and the OS dictionary entry.
            browser.spellChecker().customDictionary().remove("sentense")
                    .get(5, TimeUnit.SECONDS);

            load(browser, server.url("/edit"));
            // Click to focus the editable region so spell checking runs. Keep the pre-populated
            // sentence intact (see EngineTestServer for language detection requirements).
            click(browser, 60, 40);

            // Spell checking is asynchronous: renderer queries browser process, which queries
            // the OS spell checker before painting markers. Wait for the red wavy underline
            // pixels themselves rather than sleeping for a fixed duration.
            System.out.println("  Active element is " + js(browser, "document.activeElement.id")
                    + ", text is '" + js(browser, "document.getElementById('box').innerText") + "'");
            boolean marked = waitUntil(() -> countRedPixels(browser) > 0, 15000);
            System.out.println("  Red pixels in frame (spellcheck underline): " + countRedPixels(browser));
            report("Engine marked the misspelled word", marked);
            if (!marked) {
                blockedReport("Misspelled word and suggestions in context menu",
                        "Engine did not paint spellcheck markers within 15s; skipping dependent checks");
                return;
            }

            // Right-click directly on the misspelled word using its queried DOM bounding box.
            int[] rect = rectOf(browser, "bad");
            menus.clear();
            rightClick(browser, rect[0] + rect[2] / 2, rect[1] + rect[3] / 2);
            boolean got = waitUntil(() -> !menus.isEmpty(), 4000);
            System.out.println("  Selection after right-click: '"
                    + js(browser, "String(getSelection())") + "'");
            report("Received context menu parameters on right-clicking editable region", got);
            if (got) {
                ContextMenuParams params = menus.get(0);
                System.out.println("  Misspelled word: '" + params.misspelledWord() + "', suggestions: "
                        + params.dictionarySuggestions());
                report("Context menu parameters carry the misspelled word",
                        "sentense".equals(params.misspelledWord()));

                // Candidate suggestions: use context menu suggestions if populated, otherwise query
                // explicitly (on macOS, context menu suggestions are always empty; see SpellChecker#suggestions).
                List<String> items = params.dictionarySuggestions();
                if (items.isEmpty()) {
                    items = browser.spellChecker().suggestions(params.misspelledWord())
                            .get(5, TimeUnit.SECONDS);
                    System.out.println("  Context menu carried no suggestions; queried explicitly: " + items);
                }
                report("Obtained candidate suggestions (" + items + ")", !items.isEmpty());

                if (!items.isEmpty()) {
                    // Replace with the first suggestion and verify replaceMisspelling updates the text.
                    String suggestion = items.get(0);
                    browser.spellChecker().replaceMisspelling(suggestion)
                            .get(5, TimeUnit.SECONDS);
                    Thread.sleep(600);
                    String text = String.valueOf(
                            js(browser, "document.getElementById('box').innerText"));
                    report("Text contains '" + suggestion + "' after replacement",
                            text.contains(suggestion));
                    report("Original misspelled word is gone", !text.contains("sentense"));
                }

                // Adding the word to the custom dictionary must clear the misspelling indicator.
                //
                // Use customDictionary().add() rather than addToDictionary(): on macOS,
                // addToDictionary mutates the machine-wide OS spell checker permanently, whereas
                // customDictionary().add() affects only the current browser profile.
                load(browser, server.url("/edit"));
                browser.spellChecker().customDictionary().add("sentense")
                        .get(5, TimeUnit.SECONDS);
                Thread.sleep(500);
                report("Word added to custom dictionary is found via has()",
                        browser.spellChecker().customDictionary().has("sentense")
                                .get(5, TimeUnit.SECONDS));
                click(browser, 60, 40);
                // Wait for the red wavy underline to disappear once the word is in the dictionary.
                boolean cleared = waitUntil(() -> countRedPixels(browser) == 0, 15000);
                report("Red wavy underline disappeared after adding word to dictionary", cleared);
                int[] again = rectOf(browser, "bad");
                menus.clear();
                rightClick(browser, again[0] + again[2] / 2, again[1] + again[3] / 2);
                boolean second = waitUntil(() -> !menus.isEmpty(), 4000);
                if (second) {
                    String word = menus.get(0).misspelledWord();
                    System.out.println("  Right-click after adding to dictionary, misspelledWord: '" + word + "'");
                    report("Word is no longer reported as misspelled after adding to custom dictionary",
                            word.isEmpty());
                }
                browser.spellChecker().customDictionary().remove("sentense")
                        .get(5, TimeUnit.SECONDS);
            }
        } finally {
            browser.removeListener(listener);
        }
    }

    // ---------------------------------------------------------------- 2. User Data Profiles

    private static void checkUserDataProfiles(Browser browser, EngineTestServer server)
            throws Exception {
        System.out.println("\n2. Autofill User Data Profiles");

        browser.userDataProfiles().clearAsync().get(5, TimeUnit.SECONDS);
        Thread.sleep(300);
        report("No profiles remain after clearAsync()",
                browser.userDataProfiles().allAsync().get(5, TimeUnit.SECONDS).isEmpty());

        Address address = Address.builder("CN")
                .streetAddress("\u5357\u4eac\u897f\u8def 1266 \u53f7")
                .city("\u4e0a\u6d77")
                .state("\u4e0a\u6d77\u5e02")
                .zip("200040")
                .build();
        UserDataProfile profile = UserDataProfile.builder(address)
                .fullName("\u5f20\u4e09")
                .email("zhangsan@example.com")
                .companyName("\u67d0\u67d0\u79d1\u6280")
                .phoneNumber("13800138000")
                .build();
        String guid = browser.userDataProfiles().addAsync(profile).get(5, TimeUnit.SECONDS);
        report("Stored a profile and received GUID (" + guid + ")", !guid.isEmpty());
        Thread.sleep(500);

        List<UserDataProfile> all = browser.userDataProfiles().allAsync().get(5, TimeUnit.SECONDS);
        report("Read back exactly 1 profile", all.size() == 1);
        if (all.size() == 1) {
            UserDataProfile back = all.get(0);
            System.out.println("  Read back: " + back);
            report("Full name matches", "\u5f20\u4e09".equals(back.fullName()));
            report("Email matches", "zhangsan@example.com".equals(back.email()));
            report("Phone matches and was normalized by country (" + back.phoneNumber() + ")",
                    back.phoneNumber().contains("13800138000")
                            || back.phoneNumber().replaceAll("\\D", "").endsWith("13800138000"));
            report("City matches", "\u4e0a\u6d77".equals(back.address().city()));
            report("ZIP code matches", "200040".equals(back.address().zip()));
            report("Country code matches", "CN".equals(back.address().countryCode()));
            report("GUID matches the returned identifier", guid.equals(back.guid()));
        }

        report("Removing by GUID returns true",
                browser.userDataProfiles().remove(guid).get(5, TimeUnit.SECONDS));
        Thread.sleep(400);
        report("No profiles remain after removal",
                browser.userDataProfiles().allAsync().get(5, TimeUnit.SECONDS).isEmpty());
        report("Removing a non-existent GUID returns false",
                !browser.userDataProfiles().remove("no-such-guid").get(5, TimeUnit.SECONDS));
    }

    // ---------------------------------------------------------------- 3. Credit Cards

    private static void checkCreditCards(Browser browser) throws Exception {
        System.out.println("\n3. Credit Cards");

        browser.creditCards().clearAsync().get(5, TimeUnit.SECONDS);
        Thread.sleep(300);
        report("No credit cards remain after clearAsync()",
                browser.creditCards().allAsync().get(5, TimeUnit.SECONDS).isEmpty());

        // Standard public Visa test card number (not a real card).
        CreditCard card = CreditCard.builder("4111111111111111", YearMonth.of(2030, 6))
                .cardholder("ZHANG SAN")
                .build();
        String guid = browser.creditCards().addAsync(card).get(5, TimeUnit.SECONDS);
        report("Stored a card and received GUID (" + guid + ")", !guid.isEmpty());
        Thread.sleep(500);

        List<CreditCard> all = browser.creditCards().allAsync().get(5, TimeUnit.SECONDS);
        report("Read back exactly 1 card", all.size() == 1);
        if (all.size() == 1) {
            CreditCard back = all.get(0);
            System.out.println("  Read back: " + back);
            report("Cardholder matches", "ZHANG SAN".equals(back.cardholder()));
            report("Card number matches", "4111111111111111".equals(back.number()));
            report("Expiration matches", YearMonth.of(2030, 6).equals(back.expiration()));
            report("Engine identified card network as VISA",
                    back.network() == CreditCardNetwork.VISA);
        }

        report("Removing by GUID returns true",
                browser.creditCards().remove(guid).get(5, TimeUnit.SECONDS));
        Thread.sleep(400);
        report("No credit cards remain after removal",
                browser.creditCards().allAsync().get(5, TimeUnit.SECONDS).isEmpty());
    }

    // ---------------------------------------------------------------- 4. Passwords

    private static void checkPasswords(Browser browser) throws Exception {
        System.out.println("\n4. Passwords");

        browser.passwordStore().clearAsync().get(5, TimeUnit.SECONDS);
        Thread.sleep(600);
        report("No password records remain after clearAsync()",
                browser.passwordStore().allAsync().get(5, TimeUnit.SECONDS).isEmpty());

        String url = "http://127.0.0.1:" + EngineTestServer.PORT + "/login";
        report("Stored a login credential",
                browser.passwordStore().add(url, "zhangsan", "hunter2").get(5, TimeUnit.SECONDS));
        report("Stored a 'never save for this site' entry",
                browser.passwordStore().addNeverSaved("http://example.invalid/")
                        .get(5, TimeUnit.SECONDS));
        // Writes persist asynchronously to the backing store; poll until both land.
        boolean landed = waitUntil(() -> {
            try {
                return browser.passwordStore().allAsync().get(5, TimeUnit.SECONDS).size() == 2;
            } catch (Exception e) {
                return false;
            }
        }, 5000);
        report("Both entries persisted to password store", landed);

        List<PasswordRecord> saved = browser.passwordStore().allSavedAsync().get(5, TimeUnit.SECONDS);
        System.out.println("  Saved records: " + saved);
        report("allSaved contains the login credential",
                saved.stream().anyMatch(record -> "zhangsan".equals(record.login())));
        report("Returned records do not expose plaintext passwords",
                saved.stream().noneMatch(record -> record.toString().contains("hunter2")));
        List<PasswordRecord> never =
                browser.passwordStore().allNeverSavedAsync().get(5, TimeUnit.SECONDS);
        report("allNeverSaved contains the 'never save' entry", never.size() == 1);

        browser.passwordStore().removeByUrlAsync(url).get(5, TimeUnit.SECONDS);
        boolean removed = waitUntil(() -> {
            try {
                return browser.passwordStore().allSavedAsync().get(5, TimeUnit.SECONDS).isEmpty();
            } catch (Exception e) {
                return false;
            }
        }, 5000);
        report("Login credential removed by URL", removed);

        browser.passwordStore().clearAsync().get(5, TimeUnit.SECONDS);
        boolean cleared = waitUntil(() -> {
            try {
                return browser.passwordStore().allAsync().get(5, TimeUnit.SECONDS).isEmpty();
            } catch (Exception e) {
                return false;
            }
        }, 5000);
        report("No records remain after clearing all", cleared);
    }

    // ---------------------------------------------------------------- 5. Autofill on Page

    /**
     * Verifies that stored autofill profiles actually populate form fields on a web page.
     *
     * <p>End-to-end check for autofill: round-tripping storage is not enough on its own;
     * form fields on the page must actually be filled when a suggestion is selected.
     */
    private static void checkAutofillSuggestion(Browser browser, EngineTestServer server)
            throws Exception {
        System.out.println("\n5. Autofill Suggestions on Page");

        report("Autofill is enabled by default",
                browser.autofillEnabled().get(5, TimeUnit.SECONDS));
        browser.setAutofillEnabled(false).get(5, TimeUnit.SECONDS);
        report("Autofill reads back as disabled after disabling",
                !browser.autofillEnabled().get(5, TimeUnit.SECONDS));
        browser.setAutofillEnabled(true).get(5, TimeUnit.SECONDS);
        report("Autofill reads back as enabled after re-enabling",
                browser.autofillEnabled().get(5, TimeUnit.SECONDS));

        Address address = Address.builder("US")
                .streetAddress("1600 Amphitheatre Parkway")
                .city("Mountain View")
                .state("CA")
                .zip("94043")
                .build();
        browser.userDataProfiles().addAsync(UserDataProfile.builder(address)
                .fullName("John Smith")
                .email("john@example.com")
                .phoneNumber("6505550101")
                .build()).get(5, TimeUnit.SECONDS);
        Thread.sleep(800);

        // First verify default behavior without suggestion takeover: the engine's native widget
        // renders nothing in off-screen mode and does not emit takeover events.
        load(browser, server.url("/form"));
        click(browser, 60, 20);
        Thread.sleep(300);
        List<BrowserEvent.AutofillSuggestionsShown> shownEvents = new CopyOnWriteArrayList<>();
        java.util.function.Consumer<BrowserEvent> listener = event -> {
            if (event instanceof BrowserEvent.AutofillSuggestionsShown shown) {
                shownEvents.add(shown);
            }
        };
        browser.addListener(listener);
        try {
            typeChar(browser, 'J', 0x4A, 38);
            report("No suggestion events emitted when takeover is disabled",
                    !waitUntil(() -> !shownEvents.isEmpty(), 1500));

            // Enable suggestion takeover and retry.
            browser.autofillSuggestions().enable().get(5, TimeUnit.SECONDS);
            load(browser, server.url("/form"));
            click(browser, 60, 20);
            Thread.sleep(300);
            shownEvents.clear();
            typeChar(browser, 'J', 0x4A, 38);
            boolean shown = waitUntil(() -> !shownEvents.isEmpty(), 4000);
            report("Suggestion list event emitted on typing in name field with takeover enabled", shown);
            if (!shown) {
                blockedReport("Autofill suggestion contents and selection",
                        "Suggestion list was not emitted; skipping dependent checks");
                browser.userDataProfiles().clearAsync().get(5, TimeUnit.SECONDS);
                return;
            }

            BrowserEvent.AutofillSuggestionsShown first = shownEvents.get(0);
            System.out.println("  Popup bounds (" + first.x() + "," + first.y() + ") "
                    + first.width() + "x" + first.height() + ", items: " + first.suggestions());
            report("Suggestion list contains the stored profile",
                    first.suggestions().stream()
                            .anyMatch(item -> item.text().contains("John Smith")));
            report("Popup position is anchored near the name field",
                    first.y() >= 0 && first.y() < 200 && first.width() > 0);

            // Pick the first acceptable suggestion; the form should be populated.
            int index = 0;
            for (int i = 0; i < first.suggestions().size(); i++) {
                if (first.suggestions().get(i).acceptable()) {
                    index = i;
                    break;
                }
            }
            browser.autofillSuggestions().pick(index).get(5, TimeUnit.SECONDS);
            boolean filled = waitUntil(() -> {
                try {
                    Object value = js(browser, "document.getElementById('name').value");
                    return "John Smith".equals(String.valueOf(value));
                } catch (Exception e) {
                    return false;
                }
            }, 5000);
            report("Name field populated after picking a suggestion", filled);
            if (filled) {
                report("Sibling fields in the same form populated as well (city="
                                + js(browser, "document.getElementById('city').value") + ")",
                        "Mountain View".equals(String.valueOf(
                                js(browser, "document.getElementById('city').value"))));
            }
        } finally {
            browser.removeListener(listener);
            browser.autofillSuggestions().disable().get(5, TimeUnit.SECONDS);
        }
        browser.userDataProfiles().clearAsync().get(5, TimeUnit.SECONDS);
    }

    // ---------------------------------------------------------------- 6. Chrome Extensions

    private static void checkExtensions(Browser browser, EngineTestServer server)
            throws Exception {
        System.out.println("\n6. Chrome Extensions");

        Path dir = writeTestExtension();
        System.out.println("  Test extension at " + dir);

        int before = browser.extensions().listAsync().get(5, TimeUnit.SECONDS).size();
        List<io.vlinx.webview.extensions.ExtensionEvent> extensionEvents =
                new java.util.concurrent.CopyOnWriteArrayList<>();
        browser.extensions().addListener(extensionEvents::add);
        Extension extension;
        try {
            extension = browser.extensions().installAsync(dir).get(30, TimeUnit.SECONDS);
        } catch (Exception e) {
            report("Install unpacked extension (failed: " + rootCause(e) + ")", false);
            return;
        }
        System.out.println("  Installed: " + extension);
        report("Install unpacked extension", !extension.id().isEmpty());
        report("Extension name and version are readable",
                "Vlx Acceptance Extension".equals(extension.name()) && "1.0".equals(extension.version()));
        // Chromium disables unpacked extensions by default when developer mode is off.
        // The engine patch enables that preference prior to loading so the extension starts
        // enabled immediately and its content scripts can execute.
        report("Extension is enabled immediately after installation", extension.enabled());

        List<Extension> all = browser.extensions().listAsync().get(5, TimeUnit.SECONDS);
        report("Extension list grew by 1", all.size() == before + 1);
        report("Installed extension can be found by ID in list",
                all.stream().anyMatch(item -> item.id().equals(extension.id())));

        // Verify content script execution: the script appends a node with id 'vlx-extension-mark'.
        load(browser, server.url("/edit"));
        boolean injected = waitUntil(() -> {
            try {
                Object value = js(browser,
                        "document.getElementById('vlx-extension-mark') ? "
                                + "document.getElementById('vlx-extension-mark').textContent : ''");
                return "Content script visited".equals(String.valueOf(value));
            } catch (Exception e) {
                return false;
            }
        }, 8000);
        if (injected) {
            report("Extension content script executed on page", true);
        } else {
            report("Extension content script executed on page", false);
        }

        report("Disabling extension returns true",
                browser.extensions().setEnabled(extension.id(), false).get(5, TimeUnit.SECONDS));
        Thread.sleep(500);
        report("Extension is marked disabled in list after disabling",
                browser.extensions().listAsync().get(5, TimeUnit.SECONDS).stream()
                        .anyMatch(item -> item.id().equals(extension.id()) && !item.enabled()));

        report("Uninstalling extension returns true",
                browser.extensions().uninstall(extension.id()).get(10, TimeUnit.SECONDS));
        Thread.sleep(800);
        report("Extension is absent from list after uninstalling",
                browser.extensions().listAsync().get(5, TimeUnit.SECONDS).stream()
                        .noneMatch(item -> item.id().equals(extension.id())));
        report("Received install and uninstall events: " + extensionEvents,
                extensionEvents.stream().anyMatch(e -> e instanceof io.vlinx.webview.extensions.ExtensionEvent.ExtensionInstalled i
                                && i.extension().id().equals(extension.id()) && i.extension().extensions() != null)
                        && extensionEvents.stream().anyMatch(e -> e instanceof io.vlinx.webview.extensions.ExtensionEvent.ExtensionUninstalled u
                                && u.extensionId().equals(extension.id())));
    }

    /** Writes a minimal unpacked MV3 extension that injects a single marker node into the page. */
    private static Path writeTestExtension() throws IOException {
        Path dir = Path.of(System.getProperty("user.home"), "Temp",
                "vlx-webview-engine-acceptance", "extension");
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("manifest.json"), """
                {
                  "manifest_version": 3,
                  "name": "Vlx Acceptance Extension",
                  "version": "1.0",
                  "description": "Injects a single marker node into the page to verify content script execution",
                  "content_scripts": [
                    {
                      "matches": ["http://127.0.0.1/*", "http://127.0.0.1:*/*"],
                      "js": ["content.js"],
                      "run_at": "document_idle"
                    }
                  ]
                }
                """, StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("content.js"), """
                const mark = document.createElement('div');
                mark.id = 'vlx-extension-mark';
                mark.textContent = 'Content script visited';
                document.documentElement.appendChild(mark);
                """, StandardCharsets.UTF_8);
        return dir;
    }

    // ---------------------------------------------------------------- Helpers

    private static String rootCause(Throwable error) {
        Throwable cause = error;
        while (cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause.getMessage() == null ? cause.toString() : cause.getMessage();
    }

    /**
     * Counts reddish pixels in the rendered frame buffer.
     *
     * <p>Chromium renders spellcheck markers as a red wavy underline, so a positive count confirms
     * that spellcheck markers have been painted, distinguishing "spellcheck never ran" from
     * "markers painted but context menu missed them".
     */
    private static int[] lastPixels;

    private static int countRedPixels(Browser browser) {
        var frames = browser.frameBuffer();
        // poll() writes pixel data only when a new frame has arrived and returns false otherwise.
        // Retain a copy of the latest frame so polling loops can inspect the current image when
        // no newer frame was produced between checks.
        if (lastPixels == null || lastPixels.length != frames.width() * frames.height()) {
            lastPixels = new int[frames.width() * frames.height()];
            if (!frames.poll(lastPixels)) {
                lastPixels = null;
                return -1;
            }
        } else {
            frames.poll(lastPixels);
        }
        int[] pixels = lastPixels;
        int count = 0;
        for (int argb : pixels) {
            int r = (argb >> 16) & 0xFF;
            int g = (argb >> 8) & 0xFF;
            int b = argb & 0xFF;
            if (r > 150 && g < 110 && b < 110) {
                count++;
            }
        }
        return count;
    }

    private static boolean waitUntil(java.util.function.BooleanSupplier condition, long millis)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + millis;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return true;
            }
            Thread.sleep(100);
        }
        return condition.getAsBoolean();
    }

    /** Queries the page for an element's bounding box, returning [x, y, width, height] in CSS pixels. */
    private static int[] rectOf(Browser browser, String elementId) throws Exception {
        Object value = js(browser,
                "(() => { const r = document.getElementById('" + elementId
                        + "').getBoundingClientRect();"
                        + " return [r.left, r.top, r.width, r.height].join(','); })()");
        String[] parts = String.valueOf(value).split(",");
        int[] rect = new int[4];
        for (int i = 0; i < 4; i++) {
            rect[i] = (int) Math.round(Double.parseDouble(parts[i]));
        }
        return rect;
    }

    private static Object js(Browser browser, String code) throws Exception {
        return browser.executeJavaScript(code).get(15, TimeUnit.SECONDS);
    }

    /** Types a character by dispatching RAW_KEY_DOWN, CHAR, and KEY_UP so both text input and shortcuts fire. */
    private static void typeChar(Browser browser, char character,
                                 int windowsKeyCode, int nativeKeyCode) throws Exception {
        browser.sendKey(KeyEventKind.RAW_KEY_DOWN, windowsKeyCode, nativeKeyCode, 0,
                (char) 0, (char) 0).get(5, TimeUnit.SECONDS);
        browser.sendKey(KeyEventKind.CHAR, windowsKeyCode, nativeKeyCode, 0,
                character, character).get(5, TimeUnit.SECONDS);
        browser.sendKey(KeyEventKind.KEY_UP, windowsKeyCode, nativeKeyCode, 0,
                (char) 0, (char) 0).get(5, TimeUnit.SECONDS);
    }

    private static void rightClick(Browser browser, int x, int y) throws Exception {
        browser.sendMouseMove(x, y, 0).get(5, TimeUnit.SECONDS);
        browser.sendMousePress(x, y, MouseButton.RIGHT, 1, 0).get(5, TimeUnit.SECONDS);
        Thread.sleep(60);
        browser.sendMouseRelease(x, y, MouseButton.RIGHT, 1, 0).get(5, TimeUnit.SECONDS);
    }

    private static void click(Browser browser, int x, int y) throws Exception {
        browser.sendMouseMove(x, y, 0).get(5, TimeUnit.SECONDS);
        browser.sendMousePress(x, y, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
        Thread.sleep(60);
        browser.sendMouseRelease(x, y, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
    }

    private static void load(Browser browser, String url) throws Exception {
        CompletableFuture<Void> done = new CompletableFuture<>();
        java.util.function.Consumer<BrowserEvent> listener = new java.util.function.Consumer<>() {
            @Override
            public void accept(BrowserEvent event) {
                if (event instanceof BrowserEvent.LoadFinished) {
                    done.complete(null);
                    browser.removeListener(this);
                }
            }
        };
        browser.addListener(listener);
        browser.navigate(url).get(5, TimeUnit.SECONDS);
        done.get(30, TimeUnit.SECONDS);
        Thread.sleep(300);
    }

    private static Browser launch(Path host, String url) throws Exception {
        CompletableFuture<Void> loaded = new CompletableFuture<>();
        Browser browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(host)
                .url(url)
                .size(1024, 768)
                .inheritHostOutput(Boolean.getBoolean("vlxwebview.hostLog"))
                .listener(event -> {
                    if (event instanceof BrowserEvent.LoadFinished) {
                        loaded.complete(null);
                    }
                })
                .build());
        loaded.get(30, TimeUnit.SECONDS);
        Thread.sleep(300);
        return browser;
    }

    private static void report(String what, boolean ok) {
        System.out.println((ok ? "  [PASS] " : "  [FAIL] ") + what);
        if (!ok) {
            failures.add(what);
        }
    }

    private static void blockedReport(String what, String why) {
        System.out.println("  [BLOCKED] " + what + " -- " + why);
        blocked.add(what + ": " + why);
    }

    private EngineAcceptance() {
    }
}
