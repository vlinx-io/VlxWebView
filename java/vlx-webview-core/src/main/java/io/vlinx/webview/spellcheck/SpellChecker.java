package io.vlinx.webview.spellcheck;

import io.vlinx.webview.protocol.BodyWriter;
import io.vlinx.webview.protocol.HostChannel;
import io.vlinx.webview.protocol.MessageType;
import io.vlinx.webview.protocol.Results;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

/**
 * Spellcheck service obtained from {@code browser.spellChecker()}. Corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.spellcheck.SpellChecker}.
 *
 * <pre>{@code
 * browser.spellChecker().enable();
 * browser.spellChecker().addLanguage(Language.ENGLISH_US).join();
 * browser.spellChecker().customDictionary().add("VlxWebView").join();
 * }</pre>
 *
 * <h2>Inspecting Misspelled Words</h2>
 *
 * <p>When a context menu opens over an editable element, {@link io.vlinx.webview.ContextMenuParams}
 * exposes the misspelled word and candidate suggestions. Call {@link #replaceMisspelling} when the
 * user picks a suggestion, or {@link #addToDictionary} to add the word to the dictionary.
 *
 * <h2>Language Removal on macOS</h2>
 *
 * <p>Chromium delegates spellchecking on macOS to the system spellchecker ({@code NSSpellChecker}).
 * {@link #removeLanguage} is a no-op on macOS that neither modifies profile language preferences
 * nor alters system settings, returning {@code false} to indicate no language was removed (matching
 * JxBrowser's macOS behavior).
 */
public final class SpellChecker implements io.vlinx.webview.profile.ProfileService {

    /** Owning profile; see {@link io.vlinx.webview.profile.ProfileService}. */
    private volatile io.vlinx.webview.profile.Profile owningProfile;

    @Override
    public io.vlinx.webview.profile.Profile profile() {
        return owningProfile;
    }

    /** Sets the owning profile. <b>For internal use</b>. */
    public void profile(io.vlinx.webview.profile.Profile profile) {
        this.owningProfile = profile;
    }


    private static final int OP_IS_ENABLED = 0;
    private static final int OP_SET_ENABLED = 1;
    private static final int OP_LANGUAGES = 2;
    private static final int OP_ADD_LANGUAGE = 3;
    private static final int OP_REMOVE_LANGUAGE = 4;
    private static final int OP_SUGGESTIONS = 12;
    private static final int OP_REPLACE_MISSPELLING = 10;
    private static final int OP_ADD_TO_DICTIONARY = 11;

    private final HostChannel channel;
    private final Dictionary customDictionary;

    public SpellChecker(HostChannel channel) {
        this.channel = channel;
        this.customDictionary = new Dictionary(channel);
    }

    private volatile java.util.function.BooleanSupplier forbidden = () -> false;

    /** Configures which threads disallow synchronous waiting. <b>For internal use</b> by {@code Browser}. */
    public void blockingGuard(java.util.function.BooleanSupplier guard) {
        this.forbidden = java.util.Objects.requireNonNull(guard, "guard");
    }

    /** Returns whether spellchecking is enabled. */
    public boolean isEnabled() {
        return io.vlinx.webview.protocol.SyncWait.await(isEnabledAsync(), forbidden, "spell checker state");
    }

    /** Enables spellchecking so misspelled words in editable regions are highlighted. */
    public void enable() {
        io.vlinx.webview.protocol.SyncWait.await(enableAsync(), forbidden, "enabling spell checker");
    }

    /** Disables spellchecking. */
    public void disable() {
        io.vlinx.webview.protocol.SyncWait.await(disableAsync(), forbidden, "disabling spell checker");
    }

    public CompletableFuture<Boolean> isEnabledAsync() {
        return channel.send(MessageType.SPELL_CHECK, new BodyWriter().u8(OP_IS_ENABLED).toBytes())
                .thenApply(Results::bool);
    }

    public CompletableFuture<Void> enableAsync() {
        return setEnabled(true);
    }

    public CompletableFuture<Void> disableAsync() {
        return setEnabled(false);
    }

    private CompletableFuture<Void> setEnabled(boolean enabled) {
        return channel.send(MessageType.SPELL_CHECK,
                        new BodyWriter().u8(OP_SET_ENABLED).u8(enabled ? 1 : 0).toBytes())
                .thenAccept(Results::ok);
    }

    /** Returns the languages currently enabled for spellchecking. */
    public CompletableFuture<List<Language>> languages() {
        return channel.send(MessageType.SPELL_CHECK, new BodyWriter().u8(OP_LANGUAGES).toBytes())
                .thenApply(Results::strings)
                .thenApply(tags -> tags.stream().map(SpellChecker::languageFromEngineTag)
                        .collect(Collectors.toList()));
    }

    private static Language languageFromEngineTag(String tag) {
        String normalized = tag.trim();
        int separator = normalized.indexOf('-');
        if (separator < 0) separator = normalized.indexOf('_');
        return separator < 0 ? Language.of(normalized)
                : Language.of(normalized.substring(0, separator), normalized.substring(separator + 1));
    }

    /** Adds {@code language} to spellchecking, returning {@code false} if already enabled. */
    public CompletableFuture<Boolean> addLanguage(Language language) {
        return language(OP_ADD_LANGUAGE, language);
    }

    /**
     * Removes {@code language} from spellchecking, returning {@code false} if it was not present.
     *
     * <p>On macOS, this operation is a no-op that returns {@code false} without modifying profile
     * language preferences or system settings.
     */
    public CompletableFuture<Boolean> removeLanguage(Language language) {
        return language(OP_REMOVE_LANGUAGE, language);
    }

    /** Returns the custom dictionary for this profile. */
    public Dictionary customDictionary() {
        return customDictionary;
    }

    /**
     * Queries replacement suggestions for the misspelled {@code word}.
     *
     * <p><b>Required on macOS to obtain suggestions</b> because
     * {@link io.vlinx.webview.ContextMenuParams#dictionarySuggestions()} is empty on macOS: that
     * list is populated in the renderer process, whereas macOS spellchecking lives in the browser
     * process rather than Hunspell in the renderer. On Windows and Linux, context menu parameters
     * already carry suggestions.
     *
     * <p>A portable pattern checks the context menu parameters first and falls back to this query:
     *
     * <pre>{@code
     * List<String> items = params.dictionarySuggestions();
     * if (items.isEmpty() && params.hasMisspelledWord()) {
     *     items = browser.spellChecker().suggestions(params.misspelledWord()).join();
     * }
     * }</pre>
     */
    public CompletableFuture<List<String>> suggestions(String word) {
        return channel.send(MessageType.SPELL_CHECK,
                        new BodyWriter().u8(OP_SUGGESTIONS).string(word).toBytes())
                .thenApply(Results::strings);
    }

    /**
     * Replaces the misspelled word at the current caret position with {@code word}.
     *
     * <p>Typically invoked from a context menu handler after the user selects a candidate from
     * {@link io.vlinx.webview.ContextMenuParams#dictionarySuggestions()}.
     */
    public CompletableFuture<Void> replaceMisspelling(String word) {
        return channel.send(MessageType.SPELL_CHECK,
                        new BodyWriter().u8(OP_REPLACE_MISSPELLING).string(word).toBytes())
                .thenAccept(Results::ok);
    }

    /**
     * Adds {@code word} to the dictionary, matching the standard browser context menu "Add to
     * Dictionary" action.
     *
     * <p><b>On macOS, this differs from {@code customDictionary().add(word)}.</b> In addition to
     * writing to this profile's custom dictionary, it also teaches {@code word} to the OS
     * spellchecker ({@code NSSpellChecker learnWord:}), which persists machine-wide across profiles
     * and applications.
     *
     * <p>Use {@code customDictionary().add(word)} when changes should remain scoped to this profile
     * alone, and use this method only when replicating native browser context menu behavior.
     *
     * <p>{@link Dictionary#remove} removes words only from this profile's custom dictionary and
     * does not unlearn words from the system spellchecker.
     */
    public CompletableFuture<Void> addToDictionary(String word) {
        return channel.send(MessageType.SPELL_CHECK,
                        new BodyWriter().u8(OP_ADD_TO_DICTIONARY).string(word).toBytes())
                .thenAccept(Results::ok);
    }

    private CompletableFuture<Boolean> language(int op, Language language) {
        return channel.send(MessageType.SPELL_CHECK,
                        new BodyWriter().u8(op).string(language.tag()).toBytes())
                .thenApply(Results::bool);
    }
}
