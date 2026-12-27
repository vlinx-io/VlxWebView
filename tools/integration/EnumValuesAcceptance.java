package io.vlinx.webview.integration;

import io.vlinx.webview.PasswordStore;
import io.vlinx.webview.suggestions.SuggestionsPopupType;
import java.util.Arrays;
import java.util.List;

/**
 * Pure values checked against the JxBrowser 9.5.0 jar: engine.PasswordStore.value() for all seven constants (AUTO is
 * "auto"), and suggestions.SuggestionsPopupType numbering: getNumber 0..5, UNRECOGNIZED has no number
 * (IllegalArgumentException with the protobuf message), forNumber / valueOf(int) null for unknown numbers.
 */
public final class EnumValuesAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    @SuppressWarnings("deprecation")
    public static void main(String[] args) {
        List<String> values = Arrays.stream(PasswordStore.values()).map(PasswordStore::value).toList();
        System.out.println("OBSERVED PasswordStore values " + values);
        check("PasswordStore.value(): the seven values as in 9.5.0 (AUTO is auto)",
                values.equals(List.of("auto", "kwallet", "kwallet5", "gnome", "gnome-keyring", "gnome-libsecret", "basic")));

        check("SuggestionsPopupType constants as in 9.5.0", Arrays.stream(SuggestionsPopupType.values()).map(Enum::name).toList()
                .equals(List.of("SUGGESTIONS_POPUP_TYPE_UNSPECIFIED", "SUGGESTIONS_POPUP_TYPE_UNKNOWN", "PASSWORDS", "ADDRESSES",
                        "SIMPLE_VALUES", "CREDIT_CARDS", "UNRECOGNIZED")));
        check("getNumber(): 0..5 in order", SuggestionsPopupType.SUGGESTIONS_POPUP_TYPE_UNSPECIFIED.getNumber() == 0
                && SuggestionsPopupType.SUGGESTIONS_POPUP_TYPE_UNKNOWN.getNumber() == 1 && SuggestionsPopupType.PASSWORDS.getNumber() == 2
                && SuggestionsPopupType.ADDRESSES.getNumber() == 3 && SuggestionsPopupType.SIMPLE_VALUES.getNumber() == 4
                && SuggestionsPopupType.CREDIT_CARDS.getNumber() == 5);
        String message = "";
        try {
            SuggestionsPopupType.UNRECOGNIZED.getNumber();
        } catch (IllegalArgumentException expected) {
            message = expected.getMessage();
        }
        check("UNRECOGNIZED.getNumber() -> IllegalArgumentException, message as protobuf", message.equals("Can't get the number of an unknown enum value."));
        boolean all = true;
        for (int i = 0; i <= 5; i++) {
            all &= SuggestionsPopupType.forNumber(i).getNumber() == i && SuggestionsPopupType.valueOf(i) == SuggestionsPopupType.forNumber(i);
        }
        check("forNumber / valueOf(int) map each number back", all);
        check("unknown numbers -> null (-1, 6, 100)", SuggestionsPopupType.forNumber(-1) == null && SuggestionsPopupType.forNumber(6) == null
                && SuggestionsPopupType.valueOf(100) == null);
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
