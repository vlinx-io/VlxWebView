package io.vlinx.webview.navigation;

import io.vlinx.webview.Browser;
import io.vlinx.webview.LoadUrlParams;
import io.vlinx.webview.NavigationEntry;
import io.vlinx.webview.ObjectClosedException;
import io.vlinx.webview.net.NetError;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Page loading and back/forward session history controller, obtained via {@code browser.navigation()};
 * corresponds to JxBrowser's {@code com.teamdev.jxbrowser.navigation.Navigation}. Methods are
 * synchronous: they either return immediately while loading proceeds in the background, or block
 * until completion (such as {@link #loadUrlAndWait}). Blocking methods must not be invoked on the
 * Browser event callback thread. Calling methods after the browser is closed throws
 * {@link ObjectClosedException}.
 *
 * <p>Subscribe to typed navigation events via {@link #on} (e.g.,
 * {@code navigation.on(NavigationFinished.class, e -> ...)}); events are dispatched on the
 * instance's event thread.
 */
public final class Navigation implements io.vlinx.webview.event.Observable<io.vlinx.webview.navigation.event.NavigationEvent>,
        io.vlinx.webview.callback.Advisable<io.vlinx.webview.navigation.callback.NavigationCallback> {

    /** System property configuring the default wait timeout; falls back to JxBrowser's {@code jxbrowser.navigation.timeout.seconds}. */
    public static final String TIMEOUT_PROPERTY = "vlxwebview.navigation.timeout.seconds";

    /** Maximum character length for a generated data URL in {@link #loadHtml(String)}; exceeding this becomes a no-op, matching JxBrowser. */
    private static final int MAX_DATA_URL_CHARS = 2 * 1024 * 1024;

    private static final Pattern NET_ERROR_CODE = Pattern.compile("\\((-\\d+)\\)\\s*$");

    private final Browser browser;
    private final io.vlinx.webview.EventSubscriptions<io.vlinx.webview.navigation.event.NavigationEvent> subscriptions =
            new io.vlinx.webview.EventSubscriptions<>();

    /** Instantiated by {@link Browser}; not intended for direct construction by callers. */
    public Navigation(Browser browser) {
        this.browser = Objects.requireNonNull(browser, "browser");
    }

    /** Returns the default navigation wait timeout (45 seconds, overridable via system property). */
    public static Duration defaultTimeout() {
        String value = System.getProperty(TIMEOUT_PROPERTY, System.getProperty("jxbrowser.navigation.timeout.seconds"));
        if (value != null) {
            try {
                long seconds = Long.parseLong(value.trim());
                if (seconds > 0) return Duration.ofSeconds(seconds);
            } catch (NumberFormatException ignored) {
                // Fall back to the default timeout if malformed
            }
        }
        return Duration.ofSeconds(45);
    }

    public Browser browser() {
        return browser;
    }

    @Override
    public <E extends io.vlinx.webview.navigation.event.NavigationEvent> io.vlinx.webview.event.Subscription on(
            Class<E> eventClass, io.vlinx.webview.event.Observer<E> observer) {
        return subscriptions.register(eventClass, observer);
    }

    /** Adapts and dispatches {@code BrowserEvent} instances as typed navigation events. <b>Internal use only</b>; invoked by {@link Browser}. */
    public void dispatchFrom(io.vlinx.webview.BrowserEvent event) {
        io.vlinx.webview.BrowserEvent typedSource = errorPageNavigation(event);
        if (typedSource != null) {
            io.vlinx.webview.navigation.event.NavigationEvent mapped = NavigationEvents.of(this, typedSource);
            if (mapped != null) subscriptions.dispatch(mapped);
        }
        errorPageFrom(event);
    }

    /** Pending failed main-frame navigation event waiting for the engine's error page commit. */
    private volatile io.vlinx.webview.BrowserEvent.NavigationFinished pendingFailure;

    /**
     * For a failed navigation that renders an error page, the host emits two finish events: first an
     * uncommitted event carrying the error code, followed by a committed event once the error page
     * loads. Chromium (and JxBrowser) reports a single event: committed, flagged as an error page,
     * with the error code. This coalesces those two events into a single typed {@code NavigationFinished};
     * aborted navigations ({@code ERR_ABORTED}) pass through unchanged. Returns the event to forward,
     * or {@code null} to hold emission until the error page commits.
     */
    private io.vlinx.webview.BrowserEvent errorPageNavigation(io.vlinx.webview.BrowserEvent event) {
        if (event instanceof io.vlinx.webview.BrowserEvent.NavigationStarted && pendingFailure != null) {
            // A new navigation started before the error page committed: flush the prior failure as uncommitted
            io.vlinx.webview.navigation.event.NavigationEvent flushed = NavigationEvents.of(this, pendingFailure);
            pendingFailure = null;
            if (flushed != null) subscriptions.dispatch(flushed);
            return event;
        }
        if (!(event instanceof io.vlinx.webview.BrowserEvent.NavigationFinished finished) || !finished.inMainFrame()) return event;
        if (!finished.committed() && finished.errorCode() != 0 && finished.errorCode() != ERR_ABORTED) {
            pendingFailure = finished;
            return null;
        }
        io.vlinx.webview.BrowserEvent.NavigationFinished failure = pendingFailure;
        if (failure != null && finished.committed() && finished.errorCode() == 0 && finished.url().equals(failure.url())) {
            pendingFailure = null;
            return new io.vlinx.webview.BrowserEvent.NavigationFinished(finished.url(), finished.frame(), true,
                    finished.sameDocument(), finished.fragmentNavigation(), failure.serverRedirect(), true, failure.errorCode());
        }
        return event;
    }

    // ---------------------------------------------------------------- Callbacks

    /** Registered navigation callbacks keyed by callback interface (at most one per type). */
    private final java.util.Map<Class<?>, io.vlinx.webview.navigation.callback.NavigationCallback> callbacks =
            new java.util.concurrent.ConcurrentHashMap<>();
    /** Dedicated daemon executor for running callbacks off the event thread. */
    private final java.util.concurrent.ExecutorService callbackThreads = java.util.concurrent.Executors.newCachedThreadPool(task -> {
        Thread thread = new Thread(task, "vlx-navigation-callback");
        thread.setDaemon(true);
        return thread;
    });

    @Override
    public <C extends io.vlinx.webview.navigation.callback.NavigationCallback> C set(Class<C> callbackClass, C callback) {
        Objects.requireNonNull(callbackClass, "callbackClass");
        Objects.requireNonNull(callback, "callback");
        C previous = callbackClass.cast(callbacks.put(callbackClass, callback));
        if (callbackClass == io.vlinx.webview.navigation.callback.StartNavigationCallback.class) browser.startNavigationHook(true);
        return previous;
    }

    @Override
    public <C extends io.vlinx.webview.navigation.callback.NavigationCallback> java.util.Optional<C> get(Class<C> callbackClass) {
        Objects.requireNonNull(callbackClass, "callbackClass");
        return java.util.Optional.ofNullable(callbackClass.cast(callbacks.get(callbackClass)));
    }

    @Override
    public <C extends io.vlinx.webview.navigation.callback.NavigationCallback> C remove(Class<C> callbackClass) {
        Objects.requireNonNull(callbackClass, "callbackClass");
        C removed = callbackClass.cast(callbacks.remove(callbackClass));
        if (callbackClass == io.vlinx.webview.navigation.callback.StartNavigationCallback.class) browser.startNavigationHook(false);
        return removed;
    }

    // ---------------------------------------------------------------- Error Pages

    /** Engine error code emitted when the server returns an HTTP error status with an empty body ({@code net::ERR_HTTP_RESPONSE_CODE_FAILURE}). */
    private static final int ERR_HTTP_RESPONSE_CODE_FAILURE = -379;
    /** Navigation superseded by a newer navigation or explicitly stopped ({@code net::ERR_ABORTED}); no error page is shown. */
    private static final int ERR_ABORTED = -3;
    /** URL and error code for a recent main-frame failure whose engine error page has not finished loading yet. */
    private volatile Object[] pendingError;

    /**
     * When a main-frame load fails, the engine loads its built-in error page; once that error page
     * finishes loading, invokes the corresponding error-page callback and replaces the document with
     * custom HTML if {@code show(html)} is returned -- provided the browser is still on the engine
     * error page and has not navigated elsewhere in the meantime.
     */
    private void errorPageFrom(io.vlinx.webview.BrowserEvent event) {
        if (event instanceof io.vlinx.webview.BrowserEvent.LoadFailed failed) {
            pendingError = failed.errorCode() == ERR_ABORTED ? null : new Object[]{failed.url(), failed.errorCode()};
            return;
        }
        if (!(event instanceof io.vlinx.webview.BrowserEvent.LoadFinished finished)) return;
        Object[] error = pendingError;
        pendingError = null;
        if (error == null) return;
        String url = (String) error[0];
        int code = (Integer) error[1];
        if (code == ERR_HTTP_RESPONSE_CODE_FAILURE) {
            var callback = get(io.vlinx.webview.navigation.callback.ShowHttpErrorPageCallback.class).orElse(null);
            if (callback == null) return;
            io.vlinx.webview.net.HttpStatus status = io.vlinx.webview.net.HttpStatus.of(finished.httpStatus());
            callbackThreads.execute(() -> {
                io.vlinx.webview.navigation.callback.ShowHttpErrorPageCallback.Response response = null;
                try {
                    response = callback.on(new io.vlinx.webview.navigation.callback.ShowHttpErrorPageCallback.Params() {
                        public String url() { return url; }
                        public io.vlinx.webview.net.HttpStatus httpStatus() { return status; }
                    });
                } catch (Throwable ignored) {
                    // Match JxBrowser: exceptions fall back to showDefault
                }
                if (response != null) response.html().ifPresent(this::replaceErrorPage);
            });
        } else {
            var callback = get(io.vlinx.webview.navigation.callback.ShowNetErrorPageCallback.class).orElse(null);
            if (callback == null) return;
            io.vlinx.webview.net.NetError netError = io.vlinx.webview.net.NetError.fromCode(code);
            callbackThreads.execute(() -> {
                io.vlinx.webview.navigation.callback.ShowNetErrorPageCallback.Response response = null;
                try {
                    response = callback.on(new io.vlinx.webview.navigation.callback.ShowNetErrorPageCallback.Params() {
                        public String url() { return url; }
                        public io.vlinx.webview.net.NetError error() { return netError; }
                    });
                } catch (Throwable ignored) {
                    // Match JxBrowser: exceptions fall back to showDefault
                }
                if (response != null) response.html().ifPresent(this::replaceErrorPage);
            });
        }
    }

    /** Replaces the current document with {@code html} if it is still on the engine's built-in error page. */
    private void replaceErrorPage(String html) {
        browser.executeJavaScript("(function(h){if(location.href.indexOf('chrome-error:')===0){document.open();document.write(h);document.close();}})("
                + jsString(html) + ")").exceptionally(e -> null);
    }

    /** Encodes a Java string as a quoted JavaScript string literal. */
    private static String jsString(String text) {
        StringBuilder out = new StringBuilder(text.length() + 16).append('"');
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\u2028' -> out.append("\\u2028");
                case '\u2029' -> out.append("\\u2029");
                default -> {
                    if (c < 0x20) out.append(String.format("\\u%04x", (int) c)); else out.append(c);
                }
            }
        }
        return out.append('"').toString();
    }

    /** Starts loading {@code url} asynchronously and returns immediately. */
    public void loadUrl(String url) {
        requireUrl(url);
        requireOpen();
        browser.navigate(url);
    }

    /** Starts loading with custom HTTP method, headers, and upload body, returning immediately. */
    public void loadUrl(LoadUrlParams params) {
        Objects.requireNonNull(params, "params");
        requireOpen();
        browser.navigate(params);
    }

    public void loadUrlAndWait(String url) {
        loadUrlAndWait(url, defaultTimeout());
    }

    public void loadUrlAndWait(LoadUrlParams params) {
        loadUrlAndWait(params, defaultTimeout());
    }

    /**
     * Loads {@code url} and blocks until the main frame finishes loading.
     *
     * @throws TimeoutException    if loading does not complete within {@code timeout}
     * @throws NavigationException if loading fails; inspect {@link NavigationException#netError()} for the cause
     */
    public void loadUrlAndWait(String url, Duration timeout) {
        requireUrl(url);
        requireTimeout(timeout);
        requireOpen();
        await(browser.navigateAndWait(url, timeout), timeout);
    }

    public void loadUrlAndWait(LoadUrlParams params, Duration timeout) {
        Objects.requireNonNull(params, "params");
        requireTimeout(timeout);
        requireOpen();
        await(browser.navigateAndWait(params, timeout), timeout);
    }

    /** Encodes {@code html} into a base64 {@code data:} URL and starts loading immediately; no-op if the resulting data URL exceeds 2 MiB of characters. */
    public void loadHtml(String html) {
        Objects.requireNonNull(html, "html");
        requireOpen();
        String url = "data:text/html;charset=utf-8;base64,"
                + Base64.getEncoder().encodeToString(html.getBytes(StandardCharsets.UTF_8));
        if (url.length() > MAX_DATA_URL_CHARS) return;
        browser.navigate(url);
    }

    /** Returns whether any frame is currently loading. */
    public boolean isLoading() {
        requireOpen();
        return browser.isLoading();
    }

    /** Navigates back one history entry; no-op if there is no previous entry. */
    public void goBack() {
        requireOpen();
        browser.goBack();
    }

    public boolean canGoBack() {
        requireOpen();
        return browser.canGoBack();
    }

    /** Navigates forward one history entry; no-op if there is no next entry. */
    public void goForward() {
        requireOpen();
        browser.goForward();
    }

    public boolean canGoForward() {
        requireOpen();
        return browser.canGoForward();
    }

    /** Stops any ongoing page load. */
    public void stop() {
        requireOpen();
        browser.stopLoad();
    }

    /** Reloads the current page, automatically resubmitting POST form data without prompting (matching JxBrowser 9.5.0). */
    public void reload() {
        requireOpen();
        browser.reloadResubmitting(false);
    }

    /** Reloads the current page bypassing cached resources, automatically resubmitting POST form data without prompting (matching JxBrowser 9.5.0). */
    public void reloadIgnoringCache() {
        requireOpen();
        browser.reloadResubmitting(true);
    }

    /**
     * Reloads the current page, consulting {@link io.vlinx.webview.browser.callback.BeforeFormRepostCallback}
     * first if the page resulted from a POST submission; cancels reload if canceled or if no callback is registered.
     */
    public void reloadAndCheckForRepost() {
        requireOpen();
        browser.reloadCheckingRepost(false);
    }

    /** Same as {@link #reloadAndCheckForRepost()}, bypassing cached resources. */
    public void reloadIgnoringCacheAndCheckForRepost() {
        requireOpen();
        browser.reloadCheckingRepost(true);
    }

    /** Returns the number of entries in the session history. */
    public int entryCount() {
        return entries().size();
    }

    /** Returns the index of the current history entry, or {@code -1} if history is empty. */
    public int currentEntryIndex() {
        for (NavigationEntry entry : entries()) {
            if (entry.current()) return entry.index();
        }
        return -1;
    }

    /** @throws IllegalArgumentException if {@code index} is negative or {@code >= entryCount()} */
    public NavigationEntry entryAtIndex(int index) {
        List<NavigationEntry> entries = entries();
        requireIndex(index, entries.size());
        return entries.get(index);
    }

    /**
     * Navigates directly to the history entry at {@code index} via DevTools
     * {@code Page.navigateToHistoryEntry} (since CEF natively exposes only back/forward steps).
     *
     * @throws IllegalArgumentException if {@code index} is negative or {@code >= entryCount()}
     */
    public void goToIndex(int index) {
        requireIndex(index, entryCount());
        String history = join(browser.devToolsCall("Page.getNavigationHistory", "{}"));
        Matcher ids = Pattern.compile("\"id\"\\s*:\\s*(\\d+)").matcher(history);
        int i = 0;
        while (ids.find()) {
            if (i++ == index) {
                join(browser.devToolsCall("Page.navigateToHistoryEntry", "{\"entryId\":" + ids.group(1) + "}"));
                return;
            }
        }
        throw new IllegalArgumentException("No navigation history entry at index " + index);
    }

    private List<NavigationEntry> entries() {
        requireOpen();
        return join(browser.navigationEntries());
    }

    private void await(CompletableFuture<Void> future, Duration timeout) {
        try {
            // The host enforces the timeout itself; add a small grace margin here solely to guard against an unresponsive host.
            future.get(timeout.toMillis() + 5_000, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.TimeoutException e) {
            future.cancel(true);
            throw new TimeoutException("Navigation timed out after " + timeout, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            throw new NavigationException("Interrupted while waiting for navigation", NetError.ABORTED);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() instanceof java.util.concurrent.CompletionException c && c.getCause() != null
                    ? c.getCause() : e.getCause();
            if (!browser.isAlive()) throw new ObjectClosedException("Browser is already closed");
            String message = String.valueOf(cause.getMessage());
            if (message.contains("Navigation timed out")) throw new TimeoutException(message, cause);
            Matcher code = NET_ERROR_CODE.matcher(message);
            NetError error = code.find() ? NetError.fromCode(Integer.parseInt(code.group(1))) : NetError.ABORTED;
            throw new NavigationException(message, error);
        }
    }

    private <T> T join(CompletableFuture<T> future) {
        try {
            return future.get(30, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting", e);
        } catch (ExecutionException | java.util.concurrent.TimeoutException e) {
            if (!browser.isAlive()) throw new ObjectClosedException("Browser is already closed");
            throw new IllegalStateException("Navigation history operation failed: " + e.getMessage(), e);
        }
    }

    private void requireOpen() {
        if (!browser.isAlive()) throw new ObjectClosedException("Browser is already closed");
    }

    private static void requireUrl(String url) {
        Objects.requireNonNull(url, "url");
        if (url.isBlank()) throw new IllegalArgumentException("URL must not be empty or blank");
    }

    private static void requireTimeout(Duration timeout) {
        Objects.requireNonNull(timeout, "timeout");
        if (timeout.isZero() || timeout.isNegative()) throw new IllegalArgumentException("Timeout must be positive");
    }

    private static void requireIndex(int index, int count) {
        if (index < 0 || index >= count) {
            throw new IllegalArgumentException("History index " + index + " is out of bounds 0.." + (count - 1));
        }
    }
}
