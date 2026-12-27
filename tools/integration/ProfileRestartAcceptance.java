package io.vlinx.webview.integration;

import io.vlinx.webview.*;
import io.vlinx.webview.card.CreditCard;
import io.vlinx.webview.extensions.Extension;
import io.vlinx.webview.net.Cookie;
import io.vlinx.webview.profile.Profile;
import io.vlinx.webview.profile.Profiles;
import io.vlinx.webview.user.Address;
import io.vlinx.webview.user.UserDataProfile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Internal CEF restart acceptance test for synthetic profiles; does not prove OS keychain isolation and never touches existing user profiles. */
public final class ProfileRestartAcceptance {
    private static int passed, failed;
    private static final List<String> errors = new ArrayList<>();
    private static final String ORIGIN = "https://profile-restart.invalid/";
    private static final String LOGIN = "synthetic-user";
    private static final String LOCAL_KEY = "vlx-restart-check";
    private static Path work, page, extension;
    private static void check(String name, boolean ok) {
        if (ok) passed++; else { failed++; errors.add(name); }
        System.out.println((ok ? "PASS " : "FAIL ") + name);
    }
    private static <T> T await(CompletableFuture<T> future) throws Exception {
        return future.get(30, TimeUnit.SECONDS);
    }
    private static Browser open(Profile profile) throws Exception {
        CompletableFuture<Void> ready = new CompletableFuture<>();
        Browser browser = Browser.launch(BrowserOptions.builder().profile(profile)
                .runtimeDirectory(work).url(page.toUri().toString())
                .listener(event -> { if (event instanceof BrowserEvent.LoadFinished) ready.complete(null); })
                .build());
        try { ready.get(30, TimeUnit.SECONDS); return browser; }
        catch (Exception error) { browser.close(); throw error; }
    }
    private static void close(Browser browser) {
        long host = browser.hostProcessId();
        List<ProcessHandle> descendants = ProcessHandle.of(host).map(p -> p.descendants().toList()).orElse(List.of());
        System.out.println("INFO hostPid=" + host + " descendantPids=" + descendants.stream().map(ProcessHandle::pid).toList());
        browser.close();
        check("host and known child processes exited after close", ProcessHandle.of(host).map(p -> !p.isAlive()).orElse(true)
                && descendants.stream().noneMatch(ProcessHandle::isAlive));
        check("instance runtime directory cleaned up after close", !Files.exists(browser.instanceDirectory()));
    }
    private static boolean passwordPresent(Browser browser) throws Exception {
        return await(browser.passwordStore().allSavedAsync()).stream()
                .anyMatch(record -> record.url().startsWith(ORIGIN) && record.login().equals(LOGIN));
    }
    private static void waitForWrites(Browser browser, String address, String card) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        boolean saved;
        do {
            saved = passwordPresent(browser)
                    && await(browser.userDataProfiles().allAsync()).stream().anyMatch(value -> value.guid().equals(address))
                    && await(browser.creditCards().allAsync()).stream().anyMatch(value -> value.guid().equals(card));
            if (!saved) Thread.sleep(50);
        } while (!saved && System.nanoTime() < deadline);
        check("synthetic address, credit card, and password metadata readable before close", saved);
    }
    private static String write(Browser browser) throws Exception {
        check("persistent cookie write accepted", await(browser.network().cookies().set(ORIGIN,
                Cookie.expiring("persistent-check", "synthetic", "profile-restart.invalid", "/",
                        Instant.now().plusSeconds(3600)))));
        check("session cookie write accepted", await(browser.network().cookies().set(ORIGIN,
                Cookie.of("session-check", "synthetic", "profile-restart.invalid", "/"))));
        await(browser.network().cookies().flush());
        await(browser.mainFrame().orElseThrow().localStorage().putItemAsync(LOCAL_KEY, "synthetic"));
        String address = await(browser.userDataProfiles().addAsync(UserDataProfile.builder(
                Address.builder("US").city("Test City").streetAddress("1 Synthetic Road").build())
                .fullName("Synthetic User").build()));
        String card = await(browser.creditCards().addAsync(CreditCard.builder("4111111111111111", YearMonth.of(2030, 6))
                .cardholder("Synthetic User").build()));
        check("password write request accepted", await(browser.passwordStore().add(ORIGIN + "login", LOGIN, "synthetic-password")));
        waitForWrites(browser, address, card);
        await(browser.network().preferenceValue("settings.a11y.caretbrowsing.enabled", "true"));
        await(browser.network().preferenceValue("net.network_prediction_options", "2"));
        await(browser.setAutofillEnabled(false));
        Extension installed = await(browser.extensions().installAsync(extension));
        check("installed extension can be listed", await(browser.extensions().listAsync()).stream().anyMatch(e -> e.id().equals(installed.id())));
        return installed.id();
    }
    private static void read(Browser browser, boolean retained, String extensionId) throws Exception {
        var cookies = await(browser.network().cookies().all());
        check(retained ? "ordinary profile persistent cookie restored across restart" : "isolated profile has no prior persistent cookie",
                cookies.stream().anyMatch(c -> c.name().equals("persistent-check")) == retained);
        check("prior session cookie not restored", cookies.stream().noneMatch(c -> c.name().equals("session-check")));
        check(retained ? "ordinary profile localStorage restored across restart" : "isolated profile has no prior localStorage value",
                await(browser.mainFrame().orElseThrow().localStorage().containsAsync(LOCAL_KEY)) == retained);
        check(retained ? "ordinary profile address restored across restart" : "isolated profile has no prior address",
                !await(browser.userDataProfiles().allAsync()).isEmpty() == retained);
        check(retained ? "ordinary profile credit card metadata restored across restart" : "isolated profile has no prior credit card metadata",
                !await(browser.creditCards().allAsync()).isEmpty() == retained);
        check(retained ? "ordinary profile password metadata restored across restart" : "isolated profile has no prior password metadata", passwordPresent(browser) == retained);
        check(retained ? "ordinary profile extension restored across restart" : "isolated profile has no prior extension",
                await(browser.extensions().listAsync()).stream().anyMatch(e -> e.id().equals(extensionId)) == retained);
        check(retained ? "ordinary profile caret browsing preference restored across restart" : "isolated profile does not inherit prior caret browsing preference",
                "true".equals(await(browser.network().preferenceValue("settings.a11y.caretbrowsing.enabled"))) == retained);
        check(retained ? "ordinary profile network prediction preference restored across restart" : "isolated profile does not inherit prior network prediction preference",
                "2".equals(await(browser.network().preferenceValue("net.network_prediction_options"))) == retained);
        check(retained ? "ordinary profile autofill preference restored across restart" : "isolated profile does not inherit prior autofill preference",
                !await(browser.autofillEnabled()) == retained);
    }
    private static long businessFiles(Path runtime) throws Exception {
        try (var paths = Files.walk(runtime)) {
            return paths.filter(p -> {
                String name = p.getFileName().toString();
                return name.equals("Cookies") || name.equals("Login Data") || name.equals("Web Data")
                        || name.equals("Local Storage") || name.equals("Extensions") || name.equals("Preferences");
            }).count();
        }
    }
    private static void inspectFiles(Path root, String phase) throws Exception {
        Path script = Path.of(System.getProperty("vlxwebview.storageProbe", "tools/integration/profile_storage_probe.py"));
        Process process = new ProcessBuilder(System.getProperty("vlxwebview.python", "python3"),
                script.toAbsolutePath().toString(), root.toString()).start();
        if (!process.waitFor(10, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new IllegalStateException("Profile file diagnostic timed out");
        }
        String counts = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        if (process.exitValue() != 0) throw new IllegalStateException("Profile file diagnostic failed");
        System.out.println("INFO storageDisk phase=" + phase + " " + counts.strip());
    }
    public static void main(String[] args) throws Exception {
        // Default macOS temp paths are long; use a short path so AF_UNIX control.sock stays within OS path limits.
        Path temporaryRoot = System.getProperty("os.name").startsWith("Windows")
                ? Path.of(System.getProperty("java.io.tmpdir")) : Path.of("/tmp");
        work = Files.createTempDirectory(temporaryRoot, "vlx-r-");
        page = work.resolve("page.html");
        Files.writeString(page, "<!doctype html><title>Synthetic storage</title><p>Internal storage test</p>");
        extension = Files.createDirectory(work.resolve("extension"));
        Files.writeString(extension.resolve("manifest.json"),
                "{\"manifest_version\":3,\"name\":\"Vlx synthetic restart\",\"version\":\"1.0\"}");
        Profiles profiles = Profiles.at(work.resolve("profiles"));
        Profile ordinary = profiles.newProfile("ordinary");
        Profile other = profiles.newProfile("other");
        Profile incognito = profiles.newIncognitoProfile("incognito");
        try {
            String installed;
            Browser browser = open(ordinary);
            try { installed = write(browser); inspectFiles(ordinary.directory(), "ordinaryAfterWrite"); }
            finally { close(browser); }
            browser = open(ordinary);
            try { read(browser, true, installed); } finally { close(browser); }
            browser = open(other);
            try { read(browser, false, installed); } finally { close(browser); }
            browser = open(incognito);
            try {
                inspectFiles(browser.instanceDirectory(), "incognitoBeforeWrite");
                installed = write(browser);
                inspectFiles(browser.instanceDirectory(), "incognitoAfterWrite");
                long business = businessFiles(browser.instanceDirectory());
                check("incognito runtime directory contains none of the listed profile data files", business == 0);
                System.out.println("INFO incognitoBusinessFiles=" + business);
            } finally { close(browser); }
            browser = open(incognito);
            try { read(browser, false, installed); } finally { close(browser); }
            check("incognito profile does not create an ordinary profile directory", !Files.exists(work.resolve("profiles/incognito")));
        } catch (Exception error) {
            failed++;
            errors.add("acceptance execution error " + error.getClass().getName());
            // Error text may contain credentials or file contents; log only the exception type so sensitive data never enters logs.
            System.out.println("FAIL acceptance execution error type=" + error.getClass().getName());
            for (StackTraceElement frame : error.getStackTrace()) System.out.println("AT " + frame);
            if (error.getCause() != null) System.out.println("CAUSE type=" + error.getCause().getClass().getName());
        } finally {
            try (var paths = Files.walk(work)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
        System.out.println("RESULT passed=" + passed + " failed=" + failed + " cleaned=" + !Files.exists(work));
        if (!errors.isEmpty()) System.exit(1);
    }
}
