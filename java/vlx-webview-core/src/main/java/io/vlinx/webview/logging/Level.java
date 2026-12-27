package io.vlinx.webview.logging;

/** Logging verbosity levels, ordered from most restrictive ({@link #OFF}) to most verbose ({@link #ALL}). */
public enum Level {
    OFF(java.util.logging.Level.OFF),
    ERROR(java.util.logging.Level.SEVERE),
    WARNING(java.util.logging.Level.WARNING),
    INFO(java.util.logging.Level.INFO),
    DEBUG(java.util.logging.Level.FINE),
    TRACE(java.util.logging.Level.FINER),
    ALL(java.util.logging.Level.ALL);

    private final java.util.logging.Level jul;

    Level(java.util.logging.Level jul) {
        this.jul = jul;
    }

    /** Returns the corresponding {@link java.util.logging.Level}. */
    public java.util.logging.Level jul() {
        return jul;
    }

    static Level of(java.util.logging.Level jul) {
        for (Level level : values()) {
            if (level.jul.equals(jul)) {
                return level;
            }
        }
        int value = jul.intValue();
        if (value >= java.util.logging.Level.SEVERE.intValue()) {
            return ERROR;
        }
        if (value >= java.util.logging.Level.WARNING.intValue()) {
            return WARNING;
        }
        if (value >= java.util.logging.Level.INFO.intValue()) {
            return INFO;
        }
        if (value >= java.util.logging.Level.FINE.intValue()) {
            return DEBUG;
        }
        return TRACE;
    }
}
