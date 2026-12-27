package io.vlinx.webview.integration;

import io.vlinx.webview.Browser;
import io.vlinx.webview.Engine;
import io.vlinx.webview.EngineOptions;
import io.vlinx.webview.RenderingMode;
import io.vlinx.webview.password.PasswordRecord;
import io.vlinx.webview.password.PasswordStore;
import io.vlinx.webview.profile.Profile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Profile.passwordStore() in an Engine works with no browser open on the profile (it goes through the profile's
 * service channel): add / all / remove / clear on a named profile with no browser, the profile's browsers see the
 * same records, other profiles do not; the records are still there after the engine restarts on the same data
 * directory. Synthetic records only; the engine uses Chromium's mock keychain, nothing reaches the system keychain.
 * Argument: a scratch directory.
 */
public final class EnginePasswordStoreAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static List<String> urls(PasswordStore store) {
        return store.all().stream().map(PasswordRecord::url).sorted().toList();
    }

    public static void main(String[] args) throws Exception {
        Path data = Path.of(args.length > 0 ? args[0] : System.getProperty("user.home") + "/Temp/vlxb-engine-passwords");
        Files.createDirectories(data);
        Engine engine = Engine.newInstance(EngineOptions.newBuilder(RenderingMode.OFF_SCREEN).userDataDir(data).build());
        try {
            Profile work = engine.profiles().newProfile("work");
            Profile other = engine.profiles().newProfile("other");
            PasswordStore store = work.passwordStore();
            check("no browser open on the profile; its password store belongs to it", work.browsers().isEmpty() && store.profile() == work);
            store.add(PasswordRecord.newBuilder("https://vault.invalid/a", "secret-a").login("alice").build());
            store.add(PasswordRecord.newBuilder("https://vault.invalid/b", "secret-b").login("bob").build());
            System.out.println("OBSERVED work " + urls(store));
            check("add with no browser open: both records read back",
                    urls(store).equals(List.of("https://vault.invalid/a", "https://vault.invalid/b")));
            check("another profile and the default profile see none of them",
                    other.passwordStore().all().isEmpty() && engine.profiles().defaultProfile().passwordStore().all().isEmpty());

            Browser browser = work.newBrowser();
            check("a browser opened on the profile sees the same records",
                    browser.passwordStore().all().stream().map(PasswordRecord::url).sorted().toList()
                            .equals(List.of("https://vault.invalid/a", "https://vault.invalid/b")));
            browser.close();

            store.remove(PasswordRecord.of("https://vault.invalid/b", "bob"));
            check("remove with no browser open: only the other record is left",
                    work.browsers().isEmpty() && urls(store).equals(List.of("https://vault.invalid/a")));
        } finally {
            engine.close();
        }

        Engine again = Engine.newInstance(EngineOptions.newBuilder(RenderingMode.OFF_SCREEN).userDataDir(data).build());
        try {
            Profile work = again.profiles().list().stream().filter(p -> p.name().equals("work")).findFirst().orElseThrow();
            List<String> kept = urls(work.passwordStore());
            System.out.println("OBSERVED after restart " + kept);
            check("after the engine restarts on the same data directory the record is still there",
                    kept.equals(List.of("https://vault.invalid/a")));
            work.passwordStore().clear();
            check("clear with no browser open: empty", work.passwordStore().all().isEmpty());
        } finally {
            again.close();
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
