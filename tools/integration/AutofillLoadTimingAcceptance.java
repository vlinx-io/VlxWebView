package io.vlinx.webview.integration;

import io.vlinx.webview.Engine;
import io.vlinx.webview.EngineOptions;
import io.vlinx.webview.RenderingMode;
import io.vlinx.webview.card.CreditCard;
import io.vlinx.webview.profile.Profile;
import io.vlinx.webview.user.UserDataProfile;
import io.vlinx.webview.user.Address;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.YearMonth;

/**
 * Profile.userDataProfiles() / Profile.creditCards() right after the engine opens a profile: Chromium loads the
 * addresses and cards from disk asynchronously, and an empty read used to be indistinguishable from "not loaded
 * yet". With the CEF that reports the load state, the very first read after each of five engine restarts already
 * has the stored address and card, with no browser open. Synthetic data; mock keychain. Argument: a scratch directory.
 * Needs a host built against a CEF whose CefAutofillStore has IsDataLoaded().
 */
public final class AutofillLoadTimingAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    public static void main(String[] args) throws Exception {
        Path data = Path.of(args.length > 0 ? args[0] : System.getProperty("user.home") + "/Temp/vlxb-autofill-timing");
        Files.createDirectories(data);
        EngineOptions options = EngineOptions.newBuilder(RenderingMode.OFF_SCREEN).userDataDir(data).build();
        Engine engine = Engine.newInstance(options);
        try {
            Profile work = engine.profiles().newProfile("work");
            Address address = Address.newBuilder("US").streetAddress("1 Synthetic Way").city("Testville").state("CA").zipCode("90000").build();
            work.userDataProfiles().add(UserDataProfile.newBuilder(address).fullName("Synthetic Person").email("person@example.invalid").build());
            work.creditCards().add(CreditCard.newBuilder("4111111111111111", YearMonth.of(2031, 7)).cardholder("Synthetic Person").build());
            check("stored one address and one card", work.userDataProfiles().all().size() == 1 && work.creditCards().all().size() == 1);
        } finally {
            engine.close();
        }
        for (int round = 1; round <= 5; round++) {
            Engine again = Engine.newInstance(options);
            try {
                Profile work = again.profiles().list().stream().filter(p -> p.name().equals("work")).findFirst().orElseThrow();
                int addresses = work.userDataProfiles().all().size();
                int cards = work.creditCards().all().size();
                System.out.println("OBSERVED restart " + round + ": first read addresses " + addresses + ", cards " + cards);
                check("restart " + round + ": the very first read already has the address and the card",
                        addresses == 1 && cards == 1 && work.browsers().isEmpty());
            } finally {
                again.close();
            }
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
