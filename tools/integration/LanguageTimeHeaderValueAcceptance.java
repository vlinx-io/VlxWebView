package io.vlinx.webview.integration;

import io.vlinx.webview.net.HttpHeader;
import io.vlinx.webview.spellcheck.Language;
import io.vlinx.webview.time.TimeRange;
import io.vlinx.webview.time.Timestamp;
import java.time.Instant;

/** Pure values only; no storage wire, page, dictionary or OS configuration. */
public final class LanguageTimeHeaderValueAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static boolean invalid(Runnable action) {
        try { action.run(); return false; }
        catch (IllegalArgumentException expected) { return true; }
    }

    public static void main(String[] args) {
        for (String code : new String[] {"EN", "en-US", "en_US", " EN "}) {
            Language language = Language.of(code);
            check("single code keeps spelling " + code,
                    language.code().equals(code.toLowerCase(java.util.Locale.ROOT)));
            check("single code has no region " + code, language.region().isEmpty());
        }
        for (String blank : new String[] {"", " ", "\t\n"}) {
            check("single blank rejected " + checks, invalid(() -> Language.of(blank)));
        }
        for (Language language : new Language[] {Language.ENGLISH_AUSTRALIA,
                Language.ENGLISH_CANADA, Language.ENGLISH_UK, Language.ENGLISH_US,
                Language.PORTUGUESE_BRAZIL, Language.PORTUGUESE_PORTUGAL}) {
            check("regional constant retains code and region " + language,
                    language.region().isPresent() && !language.code().contains("-"));
        }
        check("NONE micros", Timestamp.NONE.toMicros() == 0);
        check("NONE millis", Timestamp.NONE.toMillis() == 0);
        check("NONE seconds", Timestamp.NONE.toSeconds() == 0);
        check("NONE instant", Timestamp.NONE.toInstant().equals(Instant.EPOCH));
        check("MAX tail micros", Timestamp.MAX.toMicros() == 253402300799999999L);
        check("MAX millis", Timestamp.MAX.toMillis() == 253402300799999L);
        check("MAX seconds", Timestamp.MAX.toSeconds() == 253402300799L);
        check("MAX instant", Timestamp.MAX.toInstant().equals(
                Instant.parse("9999-12-31T23:59:59.999999Z")));
        check("seconds conversion", Timestamp.fromSeconds(12).toMicros() == 12_000_000L);
        check("millis conversion", Timestamp.fromMillis(12345).toMicros() == 12_345_000L);
        Timestamp precise = Timestamp.fromMicros(12_345_678L);
        check("micros preserved", precise.toMicros() == 12_345_678L);
        check("millis truncate", precise.toMillis() == 12345L);
        check("seconds truncate", precise.toSeconds() == 12L);
        check("instant exact micros", precise.toInstant().equals(
                Instant.ofEpochSecond(12, 345678000L)));
        check("submicro instant truncates", Timestamp.fromInstant(
                Instant.ofEpochSecond(12, 345678999L)).toMicros() == 12_345_678L);
        check("submicro epoch truncates to zero", Timestamp.fromInstant(
                Instant.ofEpochSecond(0, 999)).toMicros() == 0L);
        check("epoch factory", Timestamp.fromInstant(Instant.EPOCH).toMicros() == 0);
        check("negative seconds rejected", invalid(() -> Timestamp.fromSeconds(-1)));
        check("negative millis rejected", invalid(() -> Timestamp.fromMillis(-1)));
        check("negative micros rejected", invalid(() -> Timestamp.fromMicros(-1)));
        check("pre-epoch instant rejected", invalid(() -> Timestamp.fromInstant(
                Instant.parse("1969-12-31T23:59:59.999999Z"))));
        Timestamp first = Timestamp.fromMicros(1);
        Timestamp second = Timestamp.fromMicros(2);
        TimeRange range = TimeRange.between(first, second);
        check("between start", range.start() == first);
        check("between end", range.end() == second);
        check("equal range rejected", invalid(() -> TimeRange.between(first, first)));
        check("reverse range rejected", invalid(() -> TimeRange.between(second, first)));
        check("FULL starts at epoch", TimeRange.FULL.start().toInstant().equals(Instant.EPOCH));
        check("FULL includes MAX tail", TimeRange.FULL.end().toMicros() == 253402300799999999L);
        check("startingFrom keeps start", TimeRange.startingFrom(first).start() == first);
        check("startingFrom uses MAX", TimeRange.startingFrom(first).end() == Timestamp.MAX);
        check("upTo uses NONE", TimeRange.upTo(second).start() == Timestamp.NONE);
        check("upTo keeps end", TimeRange.upTo(second).end() == second);
        check("empty upper range rejected", invalid(() -> TimeRange.upTo(Timestamp.NONE)));
        check("empty lower range rejected", invalid(() -> TimeRange.startingFrom(Timestamp.MAX)));
        for (String blank : new String[] {"", " ", "\t\n"}) {
            check("blank header name rejected " + checks, invalid(() -> HttpHeader.of(blank, "value")));
        }
        for (String value : new String[] {"", " ", "a, b"}) {
            HttpHeader header = HttpHeader.of("X-Mixed-Case", value);
            check("header name preserved " + checks, header.name().equals("X-Mixed-Case"));
            check("header value preserved " + checks, header.value().equals(value));
        }
        HttpHeader a = HttpHeader.of("X", "one");
        HttpHeader b = HttpHeader.of("X", "two");
        check("same named headers remain independent", a.value().equals("one") && b.value().equals("two"));
        System.out.println("RESULT " + checks + "/0");
    }
}
