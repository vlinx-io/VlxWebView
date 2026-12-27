package io.vlinx.webview;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * UI language used by the browser engine. Matches JxBrowser's {@code com.teamdev.jxbrowser.engine.Language}
 * in enum constants and declaration order.
 *
 * <p>{@link #toString()} returns the Chromium language tag: language plus country joined by an underscore
 * on macOS ({@code en_gb}) and by a hyphen on other platforms ({@code en-gb}). On macOS, US English is {@code en}.
 */
public enum Language {
    AMHARIC("am", null),
    ARABIC("ar", null),
    BULGARIAN("bg", null),
    BENGALI("bn", null),
    CATALAN("ca", null),
    CZECH("cs", null),
    DANISH("da", null),
    GERMAN("de", null),
    GREEK("el", null),
    ENGLISH_US("en", Os.MAC ? null : "us"),
    ENGLISH_UK("en", "gb"),
    SPANISH_LATIN_AMERICA("es", "419"),
    SPANISH_SPAIN("es", null),
    ESTONIAN("et", null),
    PERSIAN("fa", null),
    FINNISH("fi", null),
    FILIPINO("fil", null),
    FRENCH("fr", null),
    GUJARATI("gu", null),
    HEBREW("he", null),
    HINDI("hi", null),
    CROATIAN("hr", null),
    HUNGARIAN("hu", null),
    INDONESIAN("id", null),
    ITALIAN("it", null),
    JAPANESE("ja", null),
    KANNADA("kn", null),
    KOREAN("ko", null),
    LITHUANIAN("lt", null),
    LATVIAN("lv", null),
    MALAYALAM("ml", null),
    MARATHI("mr", null),
    MALAY("ms", null),
    NORWEGIAN("nb", null),
    DUTCH("nl", null),
    POLISH("pl", null),
    PORTUGUESE_BRAZIL("pt", "br"),
    PORTUGUESE_PORTUGAL("pt", "pt"),
    ROMANIAN("ro", null),
    RUSSIAN("ru", null),
    SLOVAK("sk", null),
    SLOVENIAN("sl", null),
    SERBIAN("sr", null),
    SWEDISH("sv", null),
    SWAHILI("sw", null),
    TAMIL("ta", null),
    TELUGU("te", null),
    THAI("th", null),
    TURKISH("tr", null),
    UKRAINIAN("uk", null),
    VIETNAMESE("vi", null),
    CHINESE("zh", "cn"),
    CHINESE_TAIWAN("zh", "tw");

    /** Nested holder so enum constant initializers can reference OS detection without forward-reference errors. */
    private static final class Os {
        static final boolean MAC = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("mac");
    }

    private final String code;
    private final String country;

    Language(String code, String country) {
        this.code = code;
        this.country = country;
    }

    /** Looks up a {@link Language} matching the given Java {@link Locale}. */
    public static Optional<Language> of(Locale locale) {
        return of(locale.getLanguage(), locale.getCountry());
    }

    /**
     * Looks up a {@link Language} by language and country codes (case-insensitive). When the country does not match,
     * falls back to the entry for the same language with the lexicographically smallest country code (with countryless
     * entries ordered first); returns empty if the language itself does not match.
     *
     * @throws NullPointerException if either argument is {@code null}
     */
    public static Optional<Language> of(String language, String country) {
        Objects.requireNonNull(language, "language");
        Objects.requireNonNull(country, "country");
        List<Language> sameLanguage = new ArrayList<>();
        for (Language candidate : values()) {
            if (candidate.code.equalsIgnoreCase(language)) {
                sameLanguage.add(candidate);
                if (candidate.countryOrEmpty().equalsIgnoreCase(country)) return Optional.of(candidate);
            }
        }
        return sameLanguage.stream().min(Comparator.comparing(Language::countryOrEmpty));
    }

    private String countryOrEmpty() {
        return country == null ? "" : country;
    }

    /** Locale string passed to CEF, such as {@code en-GB}. */
    String cefLocale() {
        return country == null ? code : code + "-" + country.toUpperCase(Locale.ROOT);
    }

    @Override
    public String toString() {
        return country == null ? code : code + (Os.MAC ? "_" : "-") + country;
    }
}
