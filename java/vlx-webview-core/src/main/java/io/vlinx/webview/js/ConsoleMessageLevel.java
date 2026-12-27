package io.vlinx.webview.js;

/**
 * Severity level of a JavaScript console message.
 *
 * <p>Chromium reports four distinct levels: {@code console.debug} maps to {@link #DEBUG},
 * {@code console.log} and {@code console.info} map to {@link #LOG}, {@code console.warn} maps to
 * {@link #WARNING}, and {@code console.error} (as well as uncaught exceptions) maps to
 * {@link #LEVEL_ERROR}. {@link #VERBOSE} is retained for API compatibility and is not emitted separately by the engine.
 */
public enum ConsoleMessageLevel {
    DEBUG,
    LOG,
    WARNING,
    LEVEL_ERROR,
    VERBOSE
}
