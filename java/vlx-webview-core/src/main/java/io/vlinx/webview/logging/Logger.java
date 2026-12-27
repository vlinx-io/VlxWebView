package io.vlinx.webview.logging;

import java.util.function.Supplier;

/**
 * Logging facade for VlxWebView, backed by {@code java.util.logging} under the logger name
 * {@code io.vlinx.webview}. Standard JUL configurations ({@code logging.properties} or SLF4J's
 * {@code jul-to-slf4j} bridge) work out of the box.
 *
 * <p>The default level is {@link Level#INFO}. Messages, parameters, and throwables are forwarded
 * directly into JUL {@link java.util.logging.LogRecord} instances for formatting by active handlers.
 */
public final class Logger {

    private static final java.util.logging.Logger LOG = java.util.logging.Logger.getLogger("io.vlinx.webview");

    static {
        if (LOG.getLevel() == null) {
            LOG.setLevel(java.util.logging.Level.INFO);
        }
    }

    public static Level level() {
        java.util.logging.Level current = LOG.getLevel();
        return current == null ? Level.INFO : Level.of(current);
    }

    public static void level(Level level) {
        LOG.setLevel(level.jul());
    }

    /** Disables all logging. */
    public static void off() {
        level(Level.OFF);
    }

    public static void error(String message) {
        log(java.util.logging.Level.SEVERE, message, null);
    }

    public static void error(String message, Object... args) {
        LOG.log(java.util.logging.Level.SEVERE, message, args);
    }

    public static void error(String message, Throwable error) {
        log(java.util.logging.Level.SEVERE, message, error);
    }

    public static void error(String message, Throwable error, Supplier<String> details) {
        if (isErrorEnabled()) {
            log(java.util.logging.Level.SEVERE, message, error, new Object[]{details.get()});
        }
    }

    public static void error(String message, Throwable error, Object... args) {
        log(java.util.logging.Level.SEVERE, message, error, args);
    }

    public static void info(String message) {
        log(java.util.logging.Level.INFO, message, null);
    }

    public static void info(String message, Object... args) {
        LOG.log(java.util.logging.Level.INFO, message, args);
    }

    public static void warn(String message) {
        log(java.util.logging.Level.WARNING, message, null);
    }

    public static void warn(String message, Object... args) {
        LOG.log(java.util.logging.Level.WARNING, message, args);
    }

    public static void warn(String message, Throwable error) {
        log(java.util.logging.Level.WARNING, message, error);
    }

    public static void warn(Throwable error, Supplier<String> message) {
        if (isWarnEnabled()) {
            log(java.util.logging.Level.WARNING, message.get(), error);
        }
    }

    public static void debug(String message) {
        log(java.util.logging.Level.FINE, message, null);
    }

    public static void debug(String message, Throwable error) {
        log(java.util.logging.Level.FINE, message, error);
    }

    public static void debug(Supplier<String> message) {
        if (isDebugEnabled()) {
            log(java.util.logging.Level.FINE, message.get(), null);
        }
    }

    public static void debug(String message, Object... args) {
        if (isDebugEnabled()) {
            LOG.log(java.util.logging.Level.FINE, message, args);
        }
    }

    public static void debug(String message, Supplier<String> details) {
        if (isDebugEnabled()) {
            LOG.log(java.util.logging.Level.FINE, message, new Object[]{details.get()});
        }
    }

    public static void trace(String message, Object... args) {
        if (isTraceEnabled()) {
            LOG.log(java.util.logging.Level.FINER, message, args);
        }
    }

    public static void trace(Supplier<String> message) {
        if (isTraceEnabled()) {
            log(java.util.logging.Level.FINER, message.get(), null);
        }
    }

    public static boolean isErrorEnabled() {
        return LOG.isLoggable(java.util.logging.Level.SEVERE);
    }

    public static boolean isWarnEnabled() {
        return LOG.isLoggable(java.util.logging.Level.WARNING);
    }

    public static boolean isInfoEnabled() {
        return LOG.isLoggable(java.util.logging.Level.INFO);
    }

    public static boolean isDebugEnabled() {
        return LOG.isLoggable(java.util.logging.Level.FINE);
    }

    public static boolean isTraceEnabled() {
        return LOG.isLoggable(java.util.logging.Level.FINER);
    }

    private static void log(java.util.logging.Level level, String message, Throwable error) {
        log(level, message, error, null);
    }

    private static void log(java.util.logging.Level level, String message, Throwable error, Object[] parameters) {
        if (!LOG.isLoggable(level)) {
            return;
        }
        java.util.logging.LogRecord record = new java.util.logging.LogRecord(level, message);
        record.setLoggerName(LOG.getName());
        record.setThrown(error);
        record.setParameters(parameters);
        LOG.log(record);
    }

    private Logger() {
    }
}
