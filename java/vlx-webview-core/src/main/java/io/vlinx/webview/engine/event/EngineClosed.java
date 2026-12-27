package io.vlinx.webview.engine.event;

/**
 * Emitted once when the engine is closed, either after an explicit {@code close()} call or when
 * the host process exits unexpectedly (in which case {@link EngineCrashed} is emitted first).
 * Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.engine.event.EngineClosed}.
 */
public interface EngineClosed extends EngineEvent {
}
