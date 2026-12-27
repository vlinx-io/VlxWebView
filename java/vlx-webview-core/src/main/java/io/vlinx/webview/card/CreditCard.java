package io.vlinx.webview.card;

import java.time.Month;
import java.time.YearMonth;
import java.util.Objects;

/**
 * Represents a stored autofill credit card record.
 *
 * <p>{@code guid} and {@code network} are assigned by the engine: they start empty/unknown on newly
 * constructed instances and are populated when read back from {@link CreditCards#all()}. The card
 * network is inferred from the card number by the engine.
 *
 * <p>Card numbers are stored and returned unmasked, matching JxBrowser's {@code CreditCard.number()}.
 * By contrast, {@link io.vlinx.webview.password.PasswordRecord} exposes only the login and URL.
 */
public record CreditCard(String guid,
                         String cardholder,
                         String number,
                         Month expirationMonth,
                         int expirationYear,
                         CreditCardNetwork network) {

    public CreditCard {
        Objects.requireNonNull(expirationMonth, "expirationMonth");
        guid = guid == null ? "" : guid;
        cardholder = cardholder == null ? "" : cardholder;
        number = number == null ? "" : number;
        network = network == null ? CreditCardNetwork.UNKNOWN : network;
    }

    /** Creates a builder initialized with a card number and expiration date. Alias for {@link #newBuilder(String, YearMonth)}. */
    public static Builder builder(String number, YearMonth expiration) {
        return newBuilder(number, expiration);
    }

    /**
     * Creates a builder initialized with a card number and expiration date, corresponding to
     * JxBrowser's {@code CreditCard.newBuilder}. The card network defaults to
     * {@link CreditCardNetwork#UNKNOWN} until stored and inferred by the engine.
     *
     * @throws NullPointerException     if any argument is {@code null}
     * @throws IllegalArgumentException if {@code number} contains non-digit characters
     */
    public static Builder newBuilder(String number, YearMonth expiration) {
        Objects.requireNonNull(number, "number");
        if (!number.chars().allMatch(Character::isDigit)) {
            throw new IllegalArgumentException("The card number should consist solely of digits.");
        }
        return new Builder(number, expiration);
    }

    /** Returns the card expiration year and month. */
    public YearMonth expiration() {
        return YearMonth.of(expirationYear, expirationMonth);
    }

    public static final class Builder {
        private final String number;
        private final YearMonth expiration;
        private String cardholder = "";

        private Builder(String number, YearMonth expiration) {
            this.number = Objects.requireNonNull(number, "number");
            this.expiration = Objects.requireNonNull(expiration, "expiration");
        }

        public Builder cardholder(String value) {
            this.cardholder = Objects.requireNonNull(value, "cardholder");
            return this;
        }

        public CreditCard build() {
            return new CreditCard("", cardholder, number, expiration.getMonth(),
                    expiration.getYear(), CreditCardNetwork.UNKNOWN);
        }
    }
}
