package io.vlinx.webview.time;

import java.util.Objects;

/** Immutable UTC time interval whose start timestamp precedes its end timestamp. */
public final class TimeRange {
    public static final TimeRange FULL = between(Timestamp.NONE, Timestamp.MAX);

    private final Timestamp start;
    private final Timestamp end;

    private TimeRange(Timestamp start, Timestamp end) {
        this.start = start;
        this.end = end;
    }

    public static TimeRange between(Timestamp start, Timestamp end) {
        Objects.requireNonNull(start, "start");
        Objects.requireNonNull(end, "end");
        if (!start.toInstant().isBefore(end.toInstant())) {
            throw new IllegalArgumentException("Time range start must be before end");
        }
        return new TimeRange(start, end);
    }

    public static TimeRange startingFrom(Timestamp start) {
        return between(start, Timestamp.MAX);
    }

    public static TimeRange upTo(Timestamp end) {
        return between(Timestamp.NONE, end);
    }

    public Timestamp start() {
        return start;
    }

    public Timestamp end() {
        return end;
    }
}
