package io.vlinx.webview.integration;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.password.PasswordRecord;
import io.vlinx.webview.password.PasswordStore;
import io.vlinx.webview.time.TimeRange;
import io.vlinx.webview.time.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** PasswordRecord and the synchronous PasswordStore against the engine's password database (synthetic records only). */
public final class PasswordStoreAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static boolean throwsType(Class<? extends Throwable> type, Runnable action) {
        try { action.run(); return false; } catch (RuntimeException e) { return type.isInstance(e); }
    }

    private static List<String> urls(List<PasswordRecord> records) {
        return records.stream().map(r -> r.url() + "|" + r.login()).sorted().toList();
    }

    public static void main(String[] args) throws Exception {
        check("PasswordRecord.newBuilder null -> NPE", throwsType(NullPointerException.class, () -> PasswordRecord.newBuilder(null, "x"))
                && throwsType(NullPointerException.class, () -> PasswordRecord.newBuilder("https://a.invalid/", null))
                && throwsType(NullPointerException.class, () -> PasswordRecord.newBuilder("https://a.invalid/", "x").login(null)));
        PasswordRecord record = PasswordRecord.newBuilder("https://vault.invalid/login", "synthetic-secret").login("synthetic-user").build();
        check("PasswordRecord.url / login", record.url().equals("https://vault.invalid/login") && record.login().equals("synthetic-user") && !record.blocked());
        check("the password stays out of toString and equals", !record.toString().contains("synthetic-secret")
                && record.equals(PasswordRecord.of("https://vault.invalid/login", "synthetic-user")));

        Browser browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(400, 300).build());
        try {
            PasswordStore store = browser.passwordStore();
            store.clear();
            check("clear(): empty", store.all().isEmpty());

            store.add(record);
            List<PasswordRecord> all = store.all();
            System.out.println("OBSERVED after add " + all);
            check("add(PasswordRecord): readable as soon as add returns", all.contains(record));
            check("allSaved has it, allNeverSaved does not", store.allSaved().contains(record) && store.allNeverSaved().isEmpty());
            store.addNeverSaved("https://never.invalid/").get(5, TimeUnit.SECONDS);
            for (int i = 0; i < 50 && store.allNeverSaved().isEmpty(); i++) Thread.sleep(100);
            check("allNeverSaved lists a never-save site, allSaved does not", store.allNeverSaved().stream().anyMatch(r -> r.url().startsWith("https://never.invalid"))
                    && store.allSaved().stream().noneMatch(PasswordRecord::blocked));
            check("add(null) -> NPE", throwsType(NullPointerException.class, () -> store.add(null)));
            check("add with an empty password -> IAE", throwsType(IllegalArgumentException.class,
                    () -> store.add(PasswordRecord.newBuilder("https://vault.invalid/", "").login("u").build())));

            store.remove(record);
            check("remove: gone as soon as remove returns", !store.all().contains(record));

            // removeByUrl: same origin (scheme, host, port with defaults) only
            store.add(PasswordRecord.newBuilder("https://origin.invalid/a", "p1").login("u1").build());
            store.add(PasswordRecord.newBuilder("https://origin.invalid:443/b", "p2").login("u2").build());
            store.add(PasswordRecord.newBuilder("https://origin.invalid:8443/c", "p3").login("u3").build());
            store.add(PasswordRecord.newBuilder("http://origin.invalid/d", "p4").login("u4").build());
            store.add(PasswordRecord.newBuilder("https://other.invalid/e", "p5").login("u5").build());
            System.out.println("OBSERVED before removeByUrl " + urls(store.allSaved()));
            store.removeByUrl("https://origin.invalid/somewhere-else");
            List<String> left = urls(store.allSaved());
            System.out.println("OBSERVED after removeByUrl " + left);
            check("removeByUrl removes the same origin, keeps other ports, schemes and hosts",
                    left.stream().noneMatch(u -> u.endsWith("|u1") || u.endsWith("|u2"))
                            && left.stream().anyMatch(u -> u.endsWith("|u3")) && left.stream().anyMatch(u -> u.endsWith("|u4"))
                            && left.stream().anyMatch(u -> u.endsWith("|u5")));
            check("removeByUrl rejects blank, non-http and host-less URLs", throwsType(IllegalArgumentException.class, () -> store.removeByUrl(" "))
                    && throwsType(IllegalArgumentException.class, () -> store.removeByUrl("ftp://origin.invalid/"))
                    && throwsType(IllegalArgumentException.class, () -> store.removeByUrl("mailto:someone@origin.invalid"))
                    && throwsType(IllegalArgumentException.class, () -> store.removeByUrl("http://bad host/")));

            // clear(TimeRange)
            int before = store.all().size();
            store.clear(TimeRange.startingFrom(Timestamp.fromInstant(Instant.now().plusSeconds(3600))));
            Thread.sleep(500);
            check("clear(TimeRange in the future) removes nothing", store.all().size() == before);
            store.clear(TimeRange.startingFrom(Timestamp.fromInstant(Instant.now().minusSeconds(3600))));
            for (int i = 0; i < 50 && !store.allSaved().isEmpty(); i++) Thread.sleep(100);
            check("clear(TimeRange covering the records) removes them", store.allSaved().isEmpty());
            store.add(record);
            store.clear();
            check("clear(): empty as soon as clear returns", store.all().isEmpty());
            check("clear(null) -> NPE", throwsType(NullPointerException.class, () -> store.clear(null)));
        } finally {
            browser.close();
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
