package io.vlinx.webview.suggestions;

import io.vlinx.webview.protocol.BodyWriter;
import io.vlinx.webview.protocol.HostChannel;
import io.vlinx.webview.protocol.MessageType;
import io.vlinx.webview.protocol.Results;

import java.util.concurrent.CompletableFuture;

/**
 * Form autofill suggestions popup controller, obtained from {@code browser.autofillSuggestions()}.
 *
 * <p>Controls the dropdown list shown when focusing form fields such as name, address, or card
 * inputs.
 *
 * <h2>Why Custom Rendering Is Needed</h2>
 *
 * <p>Chromium renders the autofill dropdown in a native widget attached to the browser window. In
 * off-screen rendering mode there is no native browser window to display that widget (unlike HTML
 * date pickers, which Blink paints into an off-screen popup surface). JxBrowser handles this the
 * same way by rendering suggestions inside its {@code BrowserView} via an internal callback.
 *
 * <p>Typical three-step usage:
 *
 * <pre>{@code
 * browser.autofillSuggestions().enable().join();          // Take over suggestions UI
 * browser.addListener(event -> {
 *     if (event instanceof BrowserEvent.AutofillSuggestionsShown shown) {
 *         // Render the popup and call pick(index) when the user selects an item
 *         browser.autofillSuggestions().pick(0);
 *     }
 * });
 * }</pre>
 *
 * <p><b>Every {@code AutofillSuggestionsShown} event must be answered</b> with either {@link #pick}
 * or {@link #cancel}; otherwise the engine considers the popup still open.
 */
public final class AutofillSuggestions {

    private static final int OP_SET_ENABLED = 15;

    private final HostChannel channel;

    public AutofillSuggestions(HostChannel channel) {
        this.channel = channel;
    }

    /** Enables custom autofill suggestion handling; no {@code AutofillSuggestionsShown} events are emitted until enabled. */
    public CompletableFuture<Void> enable() {
        return setEnabled(true);
    }

    /** Disables custom autofill suggestion handling. */
    public CompletableFuture<Void> disable() {
        return setEnabled(false);
    }

    private CompletableFuture<Void> setEnabled(boolean enabled) {
        return channel.send(MessageType.AUTOFILL,
                        new BodyWriter().u8(OP_SET_ENABLED).u8(enabled ? 1 : 0).toBytes())
                .thenAccept(Results::ok);
    }

    /**
     * Accepts the suggestion at 0-based {@code index}, invoking its associated action.
     *
     * <p>The action may populate form fields or open a management UI; completion of the returned
     * future indicates that the action was invoked, not necessarily that form fields were populated.
     */
    public CompletableFuture<Void> pick(int index) {
        return channel.send(MessageType.AUTOFILL_SUGGESTION_PICK,
                        new BodyWriter().i32(index).toBytes())
                .thenAccept(Results::ok);
    }

    /** Dismisses the suggestions popup without selecting an item. */
    public CompletableFuture<Void> cancel() {
        return pick(-1);
    }
}
