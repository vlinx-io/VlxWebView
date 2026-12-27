package io.vlinx.webview.browser.callback;

import io.vlinx.webview.callback.AsyncCallbackAction;
import io.vlinx.webview.ui.Color;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Invoked when a page opens a color picker (when the user clicks an {@code <input type=color>} element
 * or script calls its {@code showPicker()} method). Register with
 * {@code browser.set(SelectColorCallback.class, ...)}; corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.browser.callback.SelectColorCallback}.
 *
 * <p>The callback runs on a dedicated callback thread and may respond asynchronously from any thread.
 * {@link Action#select(Color)} updates the input's value and dispatches {@code input} and
 * {@code change} events (matching native picker selection); {@link Action#cancel()} leaves the value
 * unchanged; {@link Action#showDialog()} delegates to the engine's built-in color picker dialog. If
 * the callback throws an exception without responding, it defaults to {@code cancel()}. When no
 * callback is registered, the engine handles color picking natively.
 */
public interface SelectColorCallback extends BrowserAsyncCallback<SelectColorCallback.Params, SelectColorCallback.Action> {

    /** Parameters of the color selection request. */
    interface Params {
        /** Current opaque color value of the input element. */
        Color defaultColor();
    }

    /** Callback response action; may only be invoked once. */
    final class Action extends AsyncCallbackAction<Action.Answer> {

        /** Color selection outcome: a chosen color, cancellation, or delegation to the engine's native dialog. */
        public record Answer(Color color, boolean dialog) {
        }

        public Action(Consumer<Answer> consumer) {
            super(consumer);
        }

        /** Selects the given color. Only RGB channels are stored; alpha is discarded (matching HTML {@code <input type=color>}). */
        public void select(Color color) {
            respond(new Answer(Objects.requireNonNull(color, "color"), false));
        }

        /** Delegates to the engine's built-in color picker dialog. */
        public void showDialog() {
            respond(new Answer(null, true));
        }

        /** Cancels color selection, keeping the input's existing value. */
        public void cancel() {
            respond(new Answer(null, false));
        }
    }
}
