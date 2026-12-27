package io.vlinx.webview.extensions;

import io.vlinx.webview.protocol.BodyWriter;
import io.vlinx.webview.protocol.HostChannel;
import io.vlinx.webview.protocol.MessageType;
import io.vlinx.webview.protocol.Results;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/**
 * Chrome extension management service obtained from {@code browser.extensions()} or {@code profile.extensions()}.
 *
 * <pre>{@code
 * Extension extension = browser.extensions().install(Path.of("/path/to/my-extension"));
 * }</pre>
 *
 * <h2>Supported Scope</h2>
 *
 * <p><b>Installs extensions so their content scripts, background scripts, and {@code chrome.*} APIs
 * run through Chromium's extension subsystem.</b>
 *
 * <p>Both unpacked extension directories and {@code .crx} packages are accepted. Unpacked extension
 * directories are the primary tested path; {@code .crx} installation delegates to Chromium's
 * {@code CrxInstaller} with off-store installation permitted.
 *
 * <p><b>Browser chrome UI elements are not provided</b>: toolbar action buttons, extension popups,
 * and extension context-menu items belong to the desktop Chrome browser shell and have no direct
 * counterpart in off-screen rendering mode.
 */
public final class Extensions implements io.vlinx.webview.profile.ProfileService, io.vlinx.webview.event.Observable<io.vlinx.webview.extensions.event.ExtensionsEvent> {

    private final io.vlinx.webview.EventSubscriptions<io.vlinx.webview.extensions.event.ExtensionsEvent> typedSubscriptions =
            new io.vlinx.webview.EventSubscriptions<>();

    /**
     * Subscribes to extension events by type: {@link io.vlinx.webview.extensions.event.ExtensionInstalled},
     * {@link io.vlinx.webview.extensions.event.ExtensionUpdated}, and
     * {@link io.vlinx.webview.extensions.event.ExtensionUninstalled}.
     * Events are emitted for extensions installed or uninstalled through this service.
     */
    @Override
    public <E extends io.vlinx.webview.extensions.event.ExtensionsEvent> io.vlinx.webview.event.Subscription on(
            Class<E> eventClass, io.vlinx.webview.event.Observer<E> observer) {
        return typedSubscriptions.register(eventClass, observer);
    }

    private record Installed(Extension extension) implements io.vlinx.webview.extensions.event.ExtensionInstalled { }

    private record Updated(Extension extension) implements io.vlinx.webview.extensions.event.ExtensionUpdated { }

    private record Uninstalled(String extensionId) implements io.vlinx.webview.extensions.event.ExtensionUninstalled { }


    /** The owning profile; see {@link io.vlinx.webview.profile.ProfileService}. */
    private volatile io.vlinx.webview.profile.Profile owningProfile;

    @Override
    public io.vlinx.webview.profile.Profile profile() {
        return owningProfile;
    }

    /** Sets the owning profile. <b>Internal use only.</b> */
    public void profile(io.vlinx.webview.profile.Profile profile) {
        this.owningProfile = profile;
    }


    private static final int OP_LIST = 0;
    private static final int OP_INSTALL = 1;
    private static final int OP_UNINSTALL = 2;
    private static final int OP_SET_ENABLED = 3;

    private final HostChannel channel;
    private final java.util.function.BooleanSupplier mustNotBlock;

    public Extensions(HostChannel channel) {
        this(channel, () -> false);
    }

    /** @param mustNotBlock returns {@code true} when the current thread must not block waiting for the host (control channel reader thread or event thread) */
    public Extensions(HostChannel channel, java.util.function.BooleanSupplier mustNotBlock) {
        this.channel = channel;
        this.mustNotBlock = mustNotBlock;
    }

    /**
     * Lists all installed extensions (both enabled and disabled), blocking until the host responds.
     *
     * @throws IllegalStateException if called on a non-blocking thread or if the host fails to respond
     */
    public List<Extension> list() {
        return io.vlinx.webview.protocol.SyncWait.await(listAsync(), mustNotBlock, "listing extensions");
    }

    /**
     * Installs an extension from a CRX file or an unpacked directory, blocking until installation completes.
     *
     * @throws ExtensionInstallationException if installation fails (e.g., invalid package or malformed manifest)
     * @throws IllegalStateException          if called on a non-blocking thread or if the host fails to respond
     */
    public Extension install(Path path) {
        java.util.Objects.requireNonNull(path, "path");
        return io.vlinx.webview.protocol.SyncWait.await(installAsync(path), mustNotBlock, "installing extension");
    }

    /**
     * Uninstalls an extension, blocking until uninstallation completes.
     *
     * @throws IllegalStateException if called on a non-blocking thread or if the host fails to respond
     */
    public void uninstall(Extension extension) {
        java.util.Objects.requireNonNull(extension, "extension");
        io.vlinx.webview.protocol.SyncWait.await(uninstall(extension.id()), mustNotBlock, "uninstalling extension");
    }

    /** Asynchronously lists all installed extensions, including disabled ones. */
    public CompletableFuture<List<Extension>> listAsync() {
        return channel.send(MessageType.EXTENSIONS, new BodyWriter().u8(OP_LIST).toBytes())
                .thenApply(Results::records)
                .thenApply(records -> toExtensions(records).stream().map(e -> e.withOwner(this)).toList());
    }

    private final java.util.List<java.util.function.Consumer<ExtensionEvent>> listeners =
            new java.util.concurrent.CopyOnWriteArrayList<>();

    /** Subscribes to install, update, and uninstall events. Events are dispatched on the future completion thread. */
    public void addListener(java.util.function.Consumer<ExtensionEvent> listener) {
        listeners.add(listener);
    }

    public void removeListener(java.util.function.Consumer<ExtensionEvent> listener) {
        listeners.remove(listener);
    }

    private void fire(ExtensionEvent event) {
        if (event instanceof ExtensionEvent.ExtensionInstalled e) typedSubscriptions.dispatch(new Installed(e.extension()));
        else if (event instanceof ExtensionEvent.ExtensionUpdated e) typedSubscriptions.dispatch(new Updated(e.extension()));
        else if (event instanceof ExtensionEvent.ExtensionUninstalled e) typedSubscriptions.dispatch(new Uninstalled(e.extensionId()));
        for (java.util.function.Consumer<ExtensionEvent> listener : listeners) {
            try {
                listener.accept(event);
            } catch (RuntimeException e) {
                System.err.println("[vlx-webview] Extension event listener threw an exception: " + e);
            }
        }
    }

    /**
     * Asynchronously installs an extension. {@code path} may point to either an unpacked directory
     * or a {@code .crx} file; the engine detects the format automatically.
     *
     * <p>If installation fails, the returned future completes exceptionally with
     * {@link ExtensionInstallationException}.
     */
    public CompletableFuture<Extension> installAsync(Path path) {
        // Snapshot existing IDs beforehand so reinstalling an existing ID emits Updated rather than Installed.
        CompletableFuture<java.util.Set<String>> before = listAsync().thenApply(all ->
                all.stream().map(Extension::id).collect(java.util.stream.Collectors.toSet()));
        return before.thenCompose(existing -> installInternal(path).thenApply(extension -> {
            fire(existing.contains(extension.id()) ? new ExtensionEvent.ExtensionUpdated(extension)
                    : new ExtensionEvent.ExtensionInstalled(extension));
            return extension;
        }));
    }

    private CompletableFuture<Extension> installInternal(Path path) {
        return channel.send(MessageType.EXTENSIONS,
                        new BodyWriter().u8(OP_INSTALL).string(path.toString()).toBytes())
                .thenApply(Results::records)
                .thenCompose(records -> {
                    if (records.isEmpty()) {
                        return CompletableFuture.failedFuture(
                                new ExtensionInstallationException("Engine returned no result"));
                    }
                    Map<String, String> record = records.get(0);
                    if (!"true".equals(record.get("success"))) {
                        String error = record.getOrDefault("error", "");
                        return CompletableFuture.failedFuture(new ExtensionInstallationException(
                                error.isEmpty() ? "Extension installation failed with no reason reported by the engine" : error));
                    }
                    String id = record.getOrDefault("id", "");
                    return listAsync().thenApply(all -> all.stream()
                            .filter(extension -> extension.id().equals(id))
                            .findFirst()
                            .orElseThrow(() -> new CompletionException(
                                    new ExtensionInstallationException(
                                            "Extension installed, but not found in the extension list: " + id))));
                });
    }

    /** Asynchronously uninstalls an extension. Resolves to {@code false} if the ID does not exist or cannot be uninstalled. */
    public CompletableFuture<Boolean> uninstallAsync(Extension extension) {
        return uninstall(extension.id());
    }

    /** Asynchronously uninstalls an extension by ID. */
    public CompletableFuture<Boolean> uninstall(String extensionId) {
        return channel.send(MessageType.EXTENSIONS,
                        new BodyWriter().u8(OP_UNINSTALL).string(extensionId).toBytes())
                .thenApply(Results::bool)
                .thenApply(ok -> {
                    if (ok) {
                        fire(new ExtensionEvent.ExtensionUninstalled(extensionId));
                    }
                    return ok;
                });
    }

    /** Asynchronously enables or disables an extension. */
    public CompletableFuture<Boolean> setEnabled(String extensionId, boolean enabled) {
        return channel.send(MessageType.EXTENSIONS, new BodyWriter().u8(OP_SET_ENABLED)
                        .string(extensionId).u8(enabled ? 1 : 0).toBytes())
                .thenApply(Results::bool);
    }

    private static List<Extension> toExtensions(List<Map<String, String>> records) {
        List<Extension> extensions = new ArrayList<>(records.size());
        for (Map<String, String> record : records) {
            extensions.add(new Extension(
                    record.getOrDefault("id", ""),
                    record.getOrDefault("name", ""),
                    record.getOrDefault("version", ""),
                    record.getOrDefault("path", ""),
                    "true".equals(record.get("enabled"))));
        }
        return extensions;
    }
}
