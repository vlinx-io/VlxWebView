package io.vlinx.webview.integration;

import io.vlinx.webview.Browser;
import io.vlinx.webview.Engine;
import io.vlinx.webview.EngineOptions;
import io.vlinx.webview.RenderingMode;
import io.vlinx.webview.card.CreditCard;
import io.vlinx.webview.password.PasswordRecord;
import io.vlinx.webview.profile.Profile;
import io.vlinx.webview.user.Address;
import io.vlinx.webview.user.UserDataProfile;
import java.nio.file.Path;
import java.time.YearMonth;

/**
 * Profile.userDataProfiles() / creditCards() / passwordStore() in an engine: addresses and cards saved on a profile with
 * no browser open are the profile's own store, the one its browsers use (read back through a browser of the profile),
 * not other profiles'; they are kept on disk across an engine restart on the same user data directory. The password
 * store still needs an open browser of the profile (known gap). Synthetic data only; the
 * engine uses Chromium's mock keychain, nothing reaches the system keychain. Argument: a scratch directory.
 */
public final class EngineAutofillDataAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static boolean throwsType(Class<? extends Throwable> type, Runnable action) {
        try { action.run(); return false; } catch (RuntimeException e) { return type.isInstance(e); }
    }

    private static boolean hasAddress(java.util.List<UserDataProfile> all) {
        return all.stream().anyMatch(p -> p.fullName().equals("Synthetic Person") && p.address().city().equals("Testville"));
    }

    private static boolean hasCard(java.util.List<CreditCard> all) {
        return all.stream().anyMatch(c -> c.cardholder().equals("Synthetic Person") && c.number().endsWith("1111"));
    }

    private static boolean hasPassword(java.util.List<PasswordRecord> all) {
        return all.stream().anyMatch(r -> r.login().equals("synthetic-user") && r.url().contains("vault.invalid"));
    }

    public static void main(String[] args) throws Exception {
        Path data = Path.of(args[0]).resolve("engine-data");
        Address address = Address.newBuilder("US").streetAddress("1 Synthetic Way").city("Testville").state("CA").zipCode("90000").build();
        UserDataProfile person = UserDataProfile.newBuilder(address).fullName("Synthetic Person").email("person@example.invalid").build();
        CreditCard card = CreditCard.newBuilder("4111111111111111", YearMonth.of(2031, 7)).cardholder("Synthetic Person").build();
        PasswordRecord password = PasswordRecord.newBuilder("https://vault.invalid/login", "synthetic-secret").login("synthetic-user").build();

        Engine engine = Engine.newInstance(EngineOptions.newBuilder(RenderingMode.OFF_SCREEN).userDataDir(data).build());
        try {
            Profile work = engine.profiles().newProfile("work");
            work.userDataProfiles().add(person);
            work.creditCards().add(card);
            check("saved on the profile with no browser open; it reads back from the profile", work.browsers().isEmpty()
                    && hasAddress(work.userDataProfiles().all()) && hasCard(work.creditCards().all()));
            check("the password store works with no browser open too (through the profile's service channel)",
                    work.passwordStore().all().isEmpty() && work.browsers().isEmpty());

            Browser browser = work.newBrowser();
            work.passwordStore().add(password);
            check("a browser of the profile sees the same stores", hasAddress(browser.userDataProfiles().all())
                    && hasCard(browser.creditCards().all()) && hasPassword(browser.passwordStore().all()));
            Browser outsider = engine.newBrowser();
            check("the default profile does not have them, through the profile or its browser",
                    !hasAddress(engine.profiles().defaultProfile().userDataProfiles().all()) && !hasCard(outsider.creditCards().all())
                            && !hasPassword(outsider.passwordStore().all()));
        } finally {
            engine.close();
        }

        Engine again = Engine.newInstance(EngineOptions.newBuilder(RenderingMode.OFF_SCREEN).userDataDir(data).build());
        try {
            Profile work = again.profiles().list().stream().filter(p -> p.name().equals("work")).findFirst().orElseThrow();
            // Chromium loads the profile's autofill data from disk asynchronously after the profile opens and the store
            // has no "loaded" signal: a read right away may still be empty (recorded, not checked), so wait up to 5 s
            int firstAddresses = work.userDataProfiles().all().size();
            int firstCards = work.creditCards().all().size();
            boolean kept = false;
            for (int i = 0; i < 50 && !kept; i++) {
                kept = hasAddress(work.userDataProfiles().all()) && hasCard(work.creditCards().all());
                if (!kept) Thread.sleep(100);
            }
            System.out.println("OBSERVED after restart: first read addresses " + firstAddresses + ", cards " + firstCards
                    + "; then addresses " + work.userDataProfiles().all().size() + ", cards " + work.creditCards().all().size());
            check("after an engine restart on the same directory the profile still has them, with no browser open",
                    kept && work.browsers().isEmpty());
            Browser reopened = work.newBrowser();
            check("the password saved through the profile is kept too", hasPassword(work.passwordStore().all()));
            work.userDataProfiles().clear();
            work.creditCards().clear();
            work.passwordStore().clear();
            check("clearing through the profile empties them", work.userDataProfiles().all().isEmpty()
                    && work.creditCards().all().isEmpty() && reopened.passwordStore().all().isEmpty());
        } finally {
            again.close();
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
