package io.vlinx.webview.spellcheck;

import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * A spellcheck language identifier, such as {@code en-US} for American English or {@code de} for
 * German.
 *
 * <p>The language code and optional region code are stored separately. The single-argument factory
 * accepts only a language code; specify a region via the two-argument factory.
 *
 * <p>Predefined constants cover the languages supported by Chromium's bundled Hunspell
 * dictionaries. Additional languages can be constructed via {@link #of(String)} or
 * {@link #of(String, String)}; availability at runtime depends on whether the engine has a matching
 * dictionary.
 */
public final class Language {

    public static final Language BULGARIAN = of("bg");
    public static final Language CATALAN = of("ca");
    public static final Language CZECH = of("cs");
    public static final Language DANISH = of("da");
    public static final Language GERMAN = of("de");
    public static final Language GREEK = of("el");
    public static final Language ENGLISH_AUSTRALIA = of("en", "AU");
    public static final Language ENGLISH_CANADA = of("en", "CA");
    public static final Language ENGLISH_UK = of("en", "GB");
    public static final Language ENGLISH_US = of("en", "US");
    public static final Language SPANISH = of("es");
    public static final Language ESTONIAN = of("et");
    public static final Language PERSIAN = of("fa");
    public static final Language FRENCH = of("fr");
    public static final Language HEBREW = of("he");
    public static final Language HINDI = of("hi");
    public static final Language CROATIAN = of("hr");
    public static final Language HUNGARIAN = of("hu");
    public static final Language INDONESIAN = of("id");
    public static final Language ITALIAN = of("it");
    public static final Language KOREAN = of("ko");
    public static final Language LITHUANIAN = of("lt");
    public static final Language LATVIAN = of("lv");
    public static final Language DUTCH = of("nl");
    public static final Language NORWEGIAN = of("nb");
    public static final Language POLISH = of("pl");
    public static final Language PORTUGUESE_BRAZIL = of("pt", "BR");
    public static final Language PORTUGUESE_PORTUGAL = of("pt", "PT");
    public static final Language ROMANIAN = of("ro");
    public static final Language RUSSIAN = of("ru");
    public static final Language SLOVAK = of("sk");
    public static final Language SLOVENIAN = of("sl");
    public static final Language SERBIAN = of("sr");
    public static final Language SWEDISH = of("sv");
    public static final Language TURKISH = of("tr");
    public static final Language UKRAINIAN = of("uk");
    public static final Language VIETNAMESE = of("vi");

    private final String code;
    private final String region;

    private Language(String code, String region) {
        this.code = code;
        this.region = region;
    }

    /** Creates a language with the given language code without trimming whitespace or parsing a region subtag. */
    public static Language of(String code) {
        Objects.requireNonNull(code, "code");
        if (code.isBlank()) {
            throw new IllegalArgumentException("Language code cannot be empty or blank");
        }
        return new Language(code.toLowerCase(Locale.ROOT), null);
    }

    /** Creates a language with a language code and region code, e.g. {@code of("en", "US")}. */
    public static Language of(String code, String region) {
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(region, "region");
        if (code.isBlank() || region.isBlank()) {
            throw new IllegalArgumentException("Language code and region code cannot be empty or blank");
        }
        return new Language(code.toLowerCase(Locale.ROOT), region.toUpperCase(Locale.ROOT));
    }

    /** Returns the lowercase language code, e.g. {@code "en"}. */
    public String code() {
        return code;
    }

    /** Returns the uppercase region code (e.g. {@code "US"}), or empty if no region was specified. */
    public Optional<String> region() {
        return Optional.ofNullable(region);
    }

    /** Returns the full language tag passed to the engine (e.g. {@code "en-US"} or {@code "de"}). */
    public String tag() {
        return region == null ? code : code + "-" + region;
    }

    @Override
    public String toString() {
        return tag();
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof Language language
                && code.equals(language.code)
                && Objects.equals(region, language.region);
    }

    @Override
    public int hashCode() {
        return Objects.hash(toString());   // Computed over the full language tag for JxBrowser compatibility
    }
}
