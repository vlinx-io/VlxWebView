package io.vlinx.webview.callback;

import java.util.Optional;

/**
 * An object capable of registering callbacks, corresponding to JxBrowser's {@code com.teamdev.jxbrowser.callback.Advisable}.
 * At most one callback may be registered per callback type, keyed by the callback interface {@code Class}.
 */
public interface Advisable<P extends Callback> {

    /** Registers (or replaces) the callback for the given type, returning the previously registered callback, or {@code null} if none was set. */
    <C extends P> C set(Class<C> callbackClass, C callback);

    /** Returns the currently registered callback for the given type, if present. */
    <C extends P> Optional<C> get(Class<C> callbackClass);

    /** Removes the callback for the given type, returning the removed callback, or {@code null} if none was set. */
    <C extends P> C remove(Class<C> callbackClass);
}
