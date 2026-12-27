package io.vlinx.webview.spellcheck;

import io.vlinx.webview.protocol.BodyWriter;
import io.vlinx.webview.protocol.HostChannel;
import io.vlinx.webview.protocol.MessageType;
import io.vlinx.webview.protocol.Results;

import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Custom spellcheck dictionary storing words (such as proper names, product names, and
 * abbreviations) that are absent from standard dictionaries and should not be flagged as misspelled.
 *
 * <p>Obtained from {@link SpellChecker#customDictionary()}. Each profile persists its custom
 * dictionary under {@code Custom Dictionary.txt} in the profile directory across restarts.
 *
 * <p><b>Loaded asynchronously.</b> The engine reads the dictionary file lazily when spellcheck is
 * first invoked; before loading finishes, {@link #words()} returns an empty list, though words
 * added via {@link #add} in the interim are preserved. Use {@link #isLoaded()} to check whether
 * loading has completed.
 */
public final class Dictionary {

    private static final int OP_WORDS = 5;
    private static final int OP_ADD = 6;
    private static final int OP_REMOVE = 7;
    private static final int OP_HAS = 8;
    private static final int OP_LOADED = 9;

    private final HostChannel channel;

    Dictionary(HostChannel channel) {
        this.channel = channel;
    }

    /** Returns the words currently in this custom dictionary. */
    public CompletableFuture<List<String>> words() {
        return send(OP_WORDS).thenApply(Results::strings);
    }

    /** Adds {@code word} to the dictionary, returning {@code false} if invalid or already present. */
    public CompletableFuture<Boolean> add(String word) {
        return send(OP_ADD, word).thenApply(Results::bool);
    }

    /**
     * Removes {@code word} from this profile's custom dictionary, returning {@code false} if not
     * present.
     *
     * <p>Does not unlearn words previously taught to the OS system spellchecker.
     */
    public CompletableFuture<Boolean> remove(String word) {
        return send(OP_REMOVE, word).thenApply(Results::bool);
    }

    /** Returns whether {@code word} is present in this custom dictionary. */
    public CompletableFuture<Boolean> has(String word) {
        return send(OP_HAS, word).thenApply(Results::bool);
    }

    /** Returns whether the custom dictionary file has finished loading. */
    public CompletableFuture<Boolean> isLoaded() {
        return send(OP_LOADED).thenApply(Results::bool);
    }

    private CompletableFuture<io.vlinx.webview.protocol.Message> send(int op) {
        return channel.send(MessageType.SPELL_CHECK, new BodyWriter().u8(op).toBytes());
    }

    private CompletableFuture<io.vlinx.webview.protocol.Message> send(int op, String word) {
        return channel.send(MessageType.SPELL_CHECK,
                new BodyWriter().u8(op).string(word).toBytes());
    }
}
