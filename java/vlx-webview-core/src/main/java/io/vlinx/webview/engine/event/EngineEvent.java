package io.vlinx.webview.engine.event;

import io.vlinx.webview.Engine;

/**
 * Base interface for engine lifecycle events, corresponding to JxBrowser's
 * {@code com.teamdev.jxbrowser.engine.event.EngineEvent}. Subscribe via
 * {@code engine.on(EngineCrashed.class, e -> ...)}.
 */
public interface EngineEvent {

    /** Returns the engine that emitted this event. */
    Engine engine();
}
