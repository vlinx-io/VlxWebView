package io.vlinx.webview.user;

import java.util.Objects;

/**
 * A postal address whose fields align with Chromium's autofill address model.
 *
 * <p>Only the country code is required. Chromium structures address fields hierarchically by
 * country, so the country code determines how the remaining fields are interpreted. Use a
 * two-letter uppercase ISO 3166-1 alpha-2 code such as {@code "CN"} or {@code "US"}.
 *
 * @param streetAddress     street address, which may span multiple lines
 * @param city              city or locality
 * @param dependentLocality sub-city administrative division (such as district or borough), or empty if none
 * @param state             state, province, or region
 * @param zip               postal or ZIP code
 * @param countryCode       two-letter uppercase ISO 3166-1 country code
 */
public record Address(String streetAddress,
                      String city,
                      String dependentLocality,
                      String state,
                      String zip,
                      String countryCode) {

    public Address {
        Objects.requireNonNull(countryCode, "countryCode");
        streetAddress = orEmpty(streetAddress);
        city = orEmpty(city);
        dependentLocality = orEmpty(dependentLocality);
        state = orEmpty(state);
        zip = orEmpty(zip);
    }

    /** Creates an address builder starting from a country code. Alias for {@link #newBuilder(String)}. */
    public static Builder builder(String countryCode) {
        return newBuilder(countryCode);
    }

    /**
     * Creates an address builder starting from a country code. Corresponds to JxBrowser's {@code Address.newBuilder}.
     *
     * @throws NullPointerException     if {@code countryCode} is null
     * @throws IllegalArgumentException if {@code countryCode} does not have exactly 2 characters
     */
    public static Builder newBuilder(String countryCode) {
        Objects.requireNonNull(countryCode, "countryCode");
        if (countryCode.length() != 2) throw new IllegalArgumentException("The country code must have 2 letters.");
        return new Builder(countryCode);
    }

    private static String orEmpty(String value) {
        return value == null ? "" : value;
    }

    public static final class Builder {
        private final String countryCode;
        private String streetAddress = "";
        private String city = "";
        private String dependentLocality = "";
        private String state = "";
        private String zip = "";

        private Builder(String countryCode) {
            this.countryCode = Objects.requireNonNull(countryCode, "countryCode");
        }

        public Builder streetAddress(String value) {
            this.streetAddress = Objects.requireNonNull(value, "streetAddress");
            return this;
        }

        public Builder city(String value) {
            this.city = Objects.requireNonNull(value, "city");
            return this;
        }

        public Builder dependentLocality(String value) {
            this.dependentLocality = Objects.requireNonNull(value, "dependentLocality");
            return this;
        }

        public Builder state(String value) {
            this.state = Objects.requireNonNull(value, "state");
            return this;
        }

        public Builder zip(String value) {
            this.zip = Objects.requireNonNull(value, "zip");
            return this;
        }

        /** Sets the postal or ZIP code. Alias for {@link #zip(String)}. */
        public Builder zipCode(String value) {
            return zip(value);
        }

        public Address build() {
            return new Address(streetAddress, city, dependentLocality, state, zip, countryCode);
        }
    }
}
