package io.vlinx.webview.engine;

/** A service owned by an {@link io.vlinx.webview.Engine}. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.engine.EngineService}. */
public interface EngineService {

    /** Returns the engine that owns this service, or {@code null} if not bound to an engine (e.g. a standalone profile collection from {@code Profiles.at}). */
    io.vlinx.webview.Engine engine();
}
