package io.vlinx.webview.time;

import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/** A UTC instant measured in microseconds since the Unix epoch. */
public interface Timestamp {
    /** An unset timestamp, whose conversions return the Unix epoch. */
    Timestamp NONE = fromMicros(0);

    /** The last microsecond of the year 9999. */
    Timestamp MAX = fromInstant(
            Instant.ofEpochSecond(253402300799L, 999999999L));

    static Timestamp fromSeconds(long seconds) {
        requireNonNegative(seconds);
        return fromMicros(TimeUnit.SECONDS.toMicros(seconds));
    }

    static Timestamp fromMillis(long milliseconds) {
        requireNonNegative(milliseconds);
        return fromMicros(TimeUnit.MILLISECONDS.toMicros(milliseconds));
    }

    static Timestamp fromMicros(long microseconds) {
        requireNonNegative(microseconds);
        return new TimestampValue(microseconds);
    }

    /** Truncates excess nanoseconds and rejects instants before the Unix epoch. */
    static Timestamp fromInstant(Instant instant) {
        Objects.requireNonNull(instant, "instant");
        return fromMicros(TimeUnit.SECONDS.toMicros(instant.getEpochSecond())
                + TimeUnit.NANOSECONDS.toMicros(instant.getNano()));
    }

    default long toMicros() {
        return ((TimestampValue) this).microseconds();
    }

    default long toMillis() {
        return TimeUnit.MICROSECONDS.toMillis(toMicros());
    }

    default long toSeconds() {
        return TimeUnit.MICROSECONDS.toSeconds(toMicros());
    }

    default Instant toInstant() {
        return Instant.ofEpochSecond(toSeconds(), (toMicros() % 1_000_000L) * 1_000L);
    }

    private static void requireNonNegative(long value) {
        if (value < 0) {
            throw new IllegalArgumentException("Timestamp must not be negative");
        }
    }
}

final class TimestampValue implements Timestamp {
    private final long microseconds;

    TimestampValue(long microseconds) {
        this.microseconds = microseconds;
    }

    long microseconds() {
        return microseconds;
    }
}
