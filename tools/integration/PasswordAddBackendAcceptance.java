package io.vlinx.webview.integration;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.password.PasswordRecord;
import io.vlinx.webview.password.PasswordStore;
import io.vlinx.webview.profile.Profiles;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

/** Synthetic profile password addition verification; public pre-validation, request ack, and backend read-back are counted separately. */
public final class PasswordAddBackendAcceptance {
    private static final String BLOCKED_URL = "https://password-add.invalid/blocked";
    private static final String SAVED_URL = "https://password-add.invalid/saved";
    private static int passed;

    private static void check(String name, boolean condition) {
        if (!condition) throw new AssertionError(name);
        passed++;
        System.out.println("PASS " + name);
    }

    private static <T> T await(CompletableFuture<T> future) throws Exception {
        return future.get(10, TimeUnit.SECONDS);
    }

    private static List<PasswordRecord> waitFor(PasswordStore store,
            Predicate<List<PasswordRecord>> condition) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        List<PasswordRecord> records;
        do {
            records = await(store.allAsync());
            if (condition.test(records)) return records;
            Thread.sleep(50);
        } while (System.nanoTime() < deadline);
        return records;
    }

    public static void main(String[] args) throws Exception {
        Path work = Path.of(System.getProperty("vlx.test.work"));
        if (!Files.isDirectory(work)) {
            throw new IllegalArgumentException("Test requires an exclusive empty working directory");
        }
        try (var entries = Files.list(work)) {
            if (entries.findAny().isPresent()) {
                throw new IllegalArgumentException("Test requires an exclusive empty working directory");
            }
        }
        Path page = work.resolve("page.html");
        Files.writeString(page, "<!doctype html><title>Synthetic password addition</title>");
        Browser browser = null;
        try {
            var profile = Profiles.at(work.resolve("profiles")).newProfile("password-add");
            CompletableFuture<Void> ready = new CompletableFuture<>();
            browser = Browser.launch(BrowserOptions.builder().profile(profile).runtimeDirectory(work)
                    .url(page.toUri().toString()).listener(event -> {
                        if (event instanceof BrowserEvent.LoadFinished) ready.complete(null);
                    }).build());
            System.out.println("HOST_PID=" + browser.hostProcessId());
            ready.get(30, TimeUnit.SECONDS);
            PasswordStore store = browser.passwordStore();

            boolean rejected = false;
            try {
                store.add(SAVED_URL, "synthetic-user", "");
            } catch (IllegalArgumentException expected) {
                rejected = true;
            }
            check("empty saved password rejected synchronously by public entry point", rejected);
            check("no saved record appears in new synthetic profile after public rejection", await(store.allSavedAsync()).isEmpty());

            check("never-saved empty password record request accepted", await(store.addNeverSaved(BLOCKED_URL)));
            List<PasswordRecord> blocked = waitFor(store, records -> records.stream().anyMatch(
                    record -> record.blocked() && BLOCKED_URL.equals(record.url())));
            check("never-saved record read back from backend", blocked.stream().anyMatch(
                    record -> record.blocked() && BLOCKED_URL.equals(record.url())));

            check("ordinary synthetic password record request accepted", await(store.add(SAVED_URL,
                    "synthetic-user", "synthetic-password")));
            List<PasswordRecord> saved = waitFor(store, records -> records.stream().anyMatch(
                    record -> !record.blocked() && SAVED_URL.equals(record.url())
                            && "synthetic-user".equals(record.login())));
            check("ordinary synthetic record read back from backend", saved.stream().anyMatch(
                    record -> !record.blocked() && SAVED_URL.equals(record.url())
                            && "synthetic-user".equals(record.login())));
            System.out.println("RESULT passed=" + passed + " failed=0 nativeRejectObserved=false persistenceVerified=false");
        } finally {
            if (browser != null) browser.close();
        }
    }
}
