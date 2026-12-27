package io.vlinx.webview.profile;

import java.util.concurrent.CompletableFuture;

/**
 * Profile-level preferences: form autofill, caret browsing (navigating and selecting page text with
 * a keyboard caret), and network prediction (DNS prefetching and preconnecting). Corresponds to
 * JxBrowser's {@code com.teamdev.jxbrowser.profile.ProfilePreferences}. The latter two map to
 * Chromium preferences {@code settings.a11y.caretbrowsing.enabled} and
 * {@code net.network_prediction_options}.
 *
 * <p>Preferences are stored in the profile directory and require an active browser instance on this
 * profile to read or write. Synchronous methods block until the host replies and must not be called
 * on the control channel reader thread or event thread; the {@code *Async} counterparts return
 * futures.
 */
public final class ProfilePreferences {

    private static final String CARET = "settings.a11y.caretbrowsing.enabled";
    private static final String PREDICTION = "net.network_prediction_options";

    private final Profile profile;

    ProfilePreferences(Profile profile) {
        this.profile = profile;
    }

    private <T> T await(CompletableFuture<T> future, String what) {
        return profile.activeBrowser().network().awaitInternal(future, what);
    }

    /** Returns whether form autofill is enabled. */
    public boolean isAutofillEnabled() {
        return await(isAutofillEnabledAsync(), "autofill state");
    }

    /** Enables autofill so saved addresses and credit cards are suggested in forms. */
    public void enableAutofill() {
        await(profile.activeBrowser().setAutofillEnabled(true), "enabling autofill");
    }

    /** Disables autofill while keeping previously saved records intact. */
    public void disableAutofill() {
        await(profile.activeBrowser().setAutofillEnabled(false), "disabling autofill");
    }

    public CompletableFuture<Boolean> isAutofillEnabledAsync() {
        return profile.activeBrowser().autofillEnabled();
    }

    /**
     * Returns whether caret browsing is enabled. When enabled, clicking non-editable text places a
     * movable caret that supports arrow-key navigation and Shift+arrow selection.
     */
    public boolean isCaretBrowsingEnabled() {
        return await(isCaretBrowsingEnabledAsync(), "caret browsing state");
    }

    public void enableCaretBrowsing() {
        await(enableCaretBrowsingAsync(), "enabling caret browsing");
    }

    public void disableCaretBrowsing() {
        await(disableCaretBrowsingAsync(), "disabling caret browsing");
    }

    public CompletableFuture<Boolean> isCaretBrowsingEnabledAsync() {
        return profile.activeBrowser().network().preferenceValue(CARET).thenApply("true"::equals);
    }

    public CompletableFuture<Void> enableCaretBrowsingAsync() {
        return profile.activeBrowser().network().preferenceValue(CARET, "true");
    }

    public CompletableFuture<Void> disableCaretBrowsingAsync() {
        return profile.activeBrowser().network().preferenceValue(CARET, "false");
    }

    /** Returns whether network prediction is enabled (any option value other than {@code 2} ("never")). */
    public boolean isNetworkPredictionEnabled() {
        return await(isNetworkPredictionEnabledAsync(), "network prediction state");
    }

    public void enableNetworkPrediction() {
        await(enableNetworkPredictionAsync(), "enabling network prediction");
    }

    public void disableNetworkPrediction() {
        await(disableNetworkPredictionAsync(), "disabling network prediction");
    }

    public CompletableFuture<Boolean> isNetworkPredictionEnabledAsync() {
        return profile.activeBrowser().network().preferenceValue(PREDICTION)
                .thenApply(value -> !"2".equals(value));
    }

    public CompletableFuture<Void> enableNetworkPredictionAsync() {
        return profile.activeBrowser().network().preferenceValue(PREDICTION, "0");
    }

    public CompletableFuture<Void> disableNetworkPredictionAsync() {
        return profile.activeBrowser().network().preferenceValue(PREDICTION, "2");
    }
}
