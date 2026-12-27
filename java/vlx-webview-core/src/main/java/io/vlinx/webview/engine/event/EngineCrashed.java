package io.vlinx.webview.engine.event;

/**
 * Emitted when the engine's native host process terminates unexpectedly (rather than via
 * {@code close()}), taking down all browsers inside it. The engine's runtime directory
 * ({@code engine.directory()}, containing host logs) is preserved on crash for diagnostics.
 * Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.engine.event.EngineCrashed}.
 */
public interface EngineCrashed extends EngineEvent {

    /** Exit code of the native host process; when killed by a signal on POSIX, equals {@code 128 + signal} (e.g. 137 for {@code SIGKILL}). */
    int exitCode();
}
