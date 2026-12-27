package io.vlinx.webview.integration;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.password.PasswordRecord;
import io.vlinx.webview.password.PasswordStore;
import io.vlinx.webview.profile.Profiles;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

/** Same-origin password deletion acceptance test on a synthetic profile; does not log passwords and does not prove OS keychain or disk flush completion. */
public final class PasswordOriginAcceptance {
    private static int passed;

    private static void check(String name, boolean condition) {
        if (!condition) throw new AssertionError(name);
        passed++;
        System.out.println("PASS " + name);
    }

    private static <T> T await(CompletableFuture<T> future) throws Exception {
        return future.get(10, TimeUnit.SECONDS);
    }

    private static boolean target(PasswordRecord record) {
        URI uri = URI.create(record.url());
        return "https".equals(uri.getScheme()) && "origin-delete.invalid".equals(uri.getHost())
                && (uri.getPort() == -1 || uri.getPort() == 443);
    }

    private static void counts(String stage, List<PasswordRecord> records) {
        long saved = records.stream().filter(record -> target(record) && !record.blocked()).count();
        long blocked = records.stream().filter(record -> target(record) && record.blocked()).count();
        long scheme = 0, port = 0, host = 0, other = 0;
        for (PasswordRecord record : records) {
            if (target(record)) continue;
            URI uri = URI.create(record.url());
            if (!"origin-delete.invalid".equals(uri.getHost())) host++;
            else if (!"https".equals(uri.getScheme())) scheme++;
            else if (uri.getPort() != -1 && uri.getPort() != 443) port++;
            else other++;
        }
        // Output category counts only; never log origin URLs, logins, passwords, or record objects.
        System.out.printf("%s [%-5s] [%s] event=%s stage=%s total=%d targetSaved=%d targetBlocked=%d"
                        + " retainedScheme=%d retainedPort=%d retainedHost=%d other=%d%n",
                java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")),
                "INFO", "system", "password_origin_diagnostic", stage, records.size(), saved, blocked,
                scheme, port, host, other);
    }

    private static List<PasswordRecord> waitFor(PasswordStore store, Predicate<List<PasswordRecord>> condition)
            throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        List<PasswordRecord> records;
        do {
            records = await(store.allAsync());
            if (condition.test(records)) return records;
            Thread.sleep(50);
        } while (System.nanoTime() < deadline);
        return records;
    }

    private static void seedTarget(PasswordStore store) throws Exception {
        check("first path password write request accepted", await(store.add("https://origin-delete.invalid/path-a",
                "synthetic-a", "synthetic-password")));
        check("explicit default-port second path write request accepted", await(store.add("https://origin-delete.invalid:443/path-b",
                "synthetic-b", "synthetic-password")));
        check("same-origin never-saved record write request accepted", await(store.addNeverSaved("https://origin-delete.invalid/blocked")));
    }

    public static void main(String[] args) throws Exception {
        Path temp = System.getProperty("os.name").startsWith("Windows")
                ? Path.of(System.getProperty("java.io.tmpdir")) : Path.of("/tmp");
        Path work = Files.createTempDirectory(temp, "vlx-pw-");
        Path page = work.resolve("page.html");
        Files.writeString(page, "<!doctype html><title>Synthetic origin deletion</title>");
        Browser browser = null;
        long hostPid = 0;
        List<ProcessHandle> knownChildren = List.of();
        try {
            var profile = Profiles.at(work.resolve("profiles")).newProfile("origin-removal");
            CompletableFuture<Void> ready = new CompletableFuture<>();
            browser = Browser.launch(BrowserOptions.builder().profile(profile).runtimeDirectory(work)
                    .url(page.toUri().toString()).listener(event -> {
                        if (event instanceof BrowserEvent.LoadFinished) ready.complete(null);
                    }).build());
            hostPid = browser.hostProcessId();
            knownChildren = ProcessHandle.of(hostPid).orElseThrow().descendants().toList();
            ready.get(30, TimeUnit.SECONDS);
            PasswordStore store = browser.passwordStore();
            seedTarget(store);
            check("non-default port write request accepted", await(store.add("https://origin-delete.invalid:8443/keep",
                    "synthetic-port", "synthetic-password")));
            check("different scheme write request accepted", await(store.add("http://origin-delete.invalid/keep",
                    "synthetic-scheme", "synthetic-password")));
            check("different host write request accepted", await(store.add("https://other-origin.invalid/keep",
                    "synthetic-host", "synthetic-password")));
            List<PasswordRecord> before = waitFor(store, records -> records.size() == 6);
            counts("beforeDelete", before);
            check("polling after writes reads three target and three retained records", before.size() == 6
                    && before.stream().filter(PasswordOriginAcceptance::target).count() == 3
                    && before.stream().filter(PasswordRecord::blocked).count() == 1);
            List<PasswordRecord> retained = before.stream().filter(record -> !target(record)).toList();

            await(store.removeByUrlAsync("https://origin-delete.invalid/another-path"));
            check("deletion request with a different path acknowledged normally", true);
            List<PasswordRecord> after = waitFor(store, records -> records.stream().noneMatch(PasswordOriginAcceptance::target));
            counts("afterDelete", after);
            check("deleted both same-origin saved records and one blocked record", after.size() == 3
                    && after.stream().noneMatch(PasswordOriginAcceptance::target));
            check("records with different scheme, port, or host are retained", after.containsAll(retained) && retained.containsAll(after));

            seedTarget(store);
            List<PasswordRecord> again = waitFor(store, records -> records.size() == 6);
            check("records readable again after re-seeding", again.size() == 6);
            await(store.removeByUrlAsync("https://origin-delete.invalid:443/new-path"));
            List<PasswordRecord> canonical = waitFor(store, records -> records.stream().noneMatch(PasswordOriginAcceptance::target));
            counts("afterDefaultPortDelete", canonical);
            check("explicit port 443 and omitted default port share the same origin", canonical.size() == 3 && canonical.containsAll(retained));

            for (String invalid : List.of("", " ", "file:///synthetic.html", "https://", "not-a-url")) {
                try {
                    await(store.removeByUrlAsync(invalid));
                    throw new AssertionError("invalid URL deletion was accepted");
                } catch (ExecutionException expected) {
                    check("invalid or non-HTTP(S) origin deletion completes exceptionally", true);
                }
            }
            check("retained records unchanged after invalid deletions", await(store.allAsync()).containsAll(retained));
        } finally {
            if (browser != null) browser.close();
            check("host and confirmed child processes exited", hostPid == 0
                    || (ProcessHandle.of(hostPid).map(handle -> !handle.isAlive()).orElse(true)
                    && knownChildren.stream().noneMatch(ProcessHandle::isAlive)));
            try (var paths = Files.walk(work)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
        check("synthetic profile working directory cleaned up", !Files.exists(work));
        System.out.println("RESULT passed=" + passed + " failed=0 hostPid=" + hostPid);
    }
}
