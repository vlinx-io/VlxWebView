package io.vlinx.webview.user;

import java.util.Objects;

/**
 * A user autofill profile containing name, email, company, phone number, and an {@link Address},
 * used to populate address forms on web pages.
 *
 * <p>{@code guid} is the unique identifier assigned by the engine. Leave it empty when creating a
 * new profile; the assigned identifier is populated on profiles read back via
 * {@link UserDataProfiles#all()} and is used when removing a profile.
 */
public record UserDataProfile(String guid,
                              String fullName,
                              String email,
                              String companyName,
                              String phoneNumber,
                              Address address) {

    public UserDataProfile {
        Objects.requireNonNull(address, "address");
        guid = orEmpty(guid);
        fullName = orEmpty(fullName);
        email = orEmpty(email);
        companyName = orEmpty(companyName);
        phoneNumber = orEmpty(phoneNumber);
    }

    /** Creates a user data profile builder from an address. */
    public static Builder builder(Address address) {
        return new Builder(address);
    }

    /**
     * Creates a user data profile builder from an address. Corresponds to JxBrowser's
     * {@code UserDataProfile.newBuilder}.
     *
     * @throws NullPointerException if {@code address} is null
     */
    public static Builder newBuilder(Address address) {
        return new Builder(address);
    }

    private static String orEmpty(String value) {
        return value == null ? "" : value;
    }

    public static final class Builder {
        private final Address address;
        private String fullName = "";
        private String email = "";
        private String companyName = "";
        private String phoneNumber = "";

        private Builder(Address address) {
            this.address = Objects.requireNonNull(address, "address");
        }

        public Builder fullName(String value) {
            this.fullName = Objects.requireNonNull(value, "fullName");
            return this;
        }

        public Builder email(String value) {
            this.email = Objects.requireNonNull(value, "email");
            return this;
        }

        public Builder companyName(String value) {
            this.companyName = Objects.requireNonNull(value, "companyName");
            return this;
        }

        public Builder phoneNumber(String value) {
            this.phoneNumber = Objects.requireNonNull(value, "phoneNumber");
            return this;
        }

        /** Sets the company name. Alias for {@link #companyName(String)}. */
        public Builder company(String value) {
            return companyName(value);
        }

        public UserDataProfile build() {
            return new UserDataProfile("", fullName, email, companyName, phoneNumber, address);
        }
    }
}
