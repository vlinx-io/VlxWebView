package io.vlinx.webview.javafx;

import io.vlinx.webview.Browser;
import io.vlinx.webview.FileDialogRequest;
import io.vlinx.webview.callback.HandlerRegistration;
import io.vlinx.webview.dialog.JsDialogs;
import io.vlinx.webview.download.Downloads;
import io.vlinx.webview.dialog.JsDialogRequest;
import io.vlinx.webview.dialog.JsDialogResponse;
import io.vlinx.webview.dialog.JsDialogType;
import io.vlinx.webview.download.Download;
import io.vlinx.webview.download.DownloadDecision;
import javafx.application.Platform;
import javafx.geometry.Rectangle2D;
import javafx.scene.control.Alert;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.TextInputDialog;
import javafx.stage.FileChooser;
import javafx.stage.DirectoryChooser;
import javafx.stage.Screen;
import javafx.stage.Window;

import java.io.File;
import java.util.Map;
import java.util.List;
import java.util.ArrayList;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/** Displays default callbacks on the JavaFX application thread without blocking the Browser event thread. */
final class DefaultCallbacks implements AutoCloseable {
    private final Browser browser;
    private final JsDialogs jsDialogs;
    private final Downloads downloadService;
    private final Supplier<Window> owner;
    private final Map<CompletableFuture<?>, Dialog<?>> windows = new ConcurrentHashMap<>();
    private final java.util.Set<CompletableFuture<?>> requests = ConcurrentHashMap.newKeySet();
    private HandlerRegistration dialogs;
    private HandlerRegistration downloads;
    private HandlerRegistration files;
    private DefaultContextMenuPresenter menu;
    private volatile boolean attached;
    // Each attachment captures a distinct generation token so revoked handlers cannot create new UI presentations.
    private Object attachment = null;
    private Object fileRegistration;
    private volatile boolean fileDialogEnabled = true;
    private volatile CompletableFuture<Void> ready = CompletableFuture.completedFuture(null);

    DefaultCallbacks(Browser browser, Supplier<Window> owner) {
        this(browser, browser.jsDialogs(), browser.downloads(), owner);
    }

    DefaultCallbacks(JsDialogs jsDialogs, Downloads downloadService, Supplier<Window> owner) {
        this(null, jsDialogs, downloadService, owner);
    }

    private DefaultCallbacks(Browser browser, JsDialogs jsDialogs, Downloads downloadService, Supplier<Window> owner) {
        this.browser = browser;
        this.jsDialogs = jsDialogs;
        this.downloadService = downloadService;
        this.owner = owner;
    }

    synchronized void attach() {
        if (dialogs != null) return;
        attached = true;
        Object currentAttachment = attachment = new Object();
        dialogs = jsDialogs.registerDefaultHandler(this, request -> dialog(request, currentAttachment));
        downloads = downloadService.registerDefaultHandler(this, request -> download(request, currentAttachment));
        registerFiles();
        if (menu != null) menu.attach();
        updateReady();
    }

    CompletableFuture<Void> ready() { return ready; }

    synchronized void configureContextMenu(java.util.function.Function<io.vlinx.webview.ui.Point,
            javafx.geometry.Point2D> toScreen) {
        if (browser == null) return;
        if (menu != null) menu.close();
        menu = new DefaultContextMenuPresenter(browser.contextMenu(), owner, toScreen);
        if (attached) menu.attach();
        updateReady();
    }

    synchronized void setFileDialogEnabled(boolean enabled) {
        fileDialogEnabled = enabled;
        if (!enabled) fileRegistration = null;
        if (files != null && !enabled) { files.close(); files = null; }
        registerFiles();
        updateReady();
    }

    private void registerFiles() {
        if (attached && fileDialogEnabled && browser != null && files == null) {
            Object currentAttachment = attachment;
            Object currentFileRegistration = fileRegistration = new Object();
            files = browser.registerDefaultFileDialogHandler(this,
                    request -> fileDialog(request, currentAttachment, currentFileRegistration));
        }
    }

    private void updateReady() {
        ready = CompletableFuture.allOf(dialogs == null ? CompletableFuture.completedFuture(null) : dialogs.ready(),
                downloads == null ? CompletableFuture.completedFuture(null) : downloads.ready(),
                files == null ? CompletableFuture.completedFuture(null) : files.ready(),
                menu == null ? CompletableFuture.completedFuture(null) : menu.ready());
    }

    private synchronized <T> CompletableFuture<T> request(Object expectedAttachment, Object expectedFileRegistration) {
        CompletableFuture<T> result = new CompletableFuture<>();
        if (!attached || expectedAttachment != attachment
                || (expectedFileRegistration != null
                && (!fileDialogEnabled || expectedFileRegistration != fileRegistration))) {
            result.cancel(false);
            return result;
        }
        requests.add(result);
        result.whenComplete((value, error) -> {
            requests.remove(result);
            Platform.runLater(() -> {
                Dialog<?> window = windows.remove(result);
                if (window != null) window.close();
            });
        });
        return result;
    }

    private CompletableFuture<JsDialogResponse> dialog(JsDialogRequest request, Object expectedAttachment) {
        CompletableFuture<JsDialogResponse> result = request(expectedAttachment, null);
        if (result.isDone()) return result;
        Platform.runLater(() -> {
            if (result.isDone()) return;
            try {
                Dialog<?> window;
                if (request.type() == JsDialogType.PROMPT) {
                    TextInputDialog prompt = new TextInputDialog(request.defaultText());
                    prompt.setOnHidden(event -> result.complete(prompt.getResult() == null
                            ? JsDialogResponse.cancel() : JsDialogResponse.ok(prompt.getResult())));
                    window = prompt;
                } else {
                    ButtonType accept = new ButtonType(request.type() == JsDialogType.BEFORE_UNLOAD
                            ? "Leave Page" : "OK", ButtonBar.ButtonData.OK_DONE);
                    ButtonType cancel = new ButtonType(request.type() == JsDialogType.BEFORE_UNLOAD
                            ? "Stay on Page" : "Cancel", ButtonBar.ButtonData.CANCEL_CLOSE);
                    Alert alert = new Alert(Alert.AlertType.CONFIRMATION, request.message(),
                            request.type() == JsDialogType.ALERT ? new ButtonType[]{accept}
                                    : new ButtonType[]{accept, cancel});
                    alert.setOnHidden(event -> result.complete(accept.equals(alert.getResult())
                            ? JsDialogResponse.ok() : JsDialogResponse.cancel()));
                    window = alert;
                }
                window.setTitle(request.type() == JsDialogType.BEFORE_UNLOAD ? "Leave This Page?" : "Page Message");
                window.setHeaderText(null);
                window.setContentText(request.message());
                Window parent = owner.get();
                if (parent != null) window.initOwner(parent);
                Screen target = Screen.getScreens().stream().filter(screen -> screen != Screen.getPrimary())
                        .findFirst().orElse(Screen.getPrimary());
                Rectangle2D bounds = target.getVisualBounds();
                window.setX(bounds.getMinX() + Math.max(0, (bounds.getWidth() - 400) / 2));
                window.setY(bounds.getMinY() + Math.max(0, (bounds.getHeight() - 200) / 2));
                windows.put(result, window);
                if (result.isDone()) { window.close(); return; }
                window.show();
            } catch (RuntimeException error) {
                result.completeExceptionally(error);
            }
        });
        return result;
    }

    private CompletableFuture<DownloadDecision> download(Download download, Object expectedAttachment) {
        CompletableFuture<DownloadDecision> result = request(expectedAttachment, null);
        if (result.isDone()) return result;
        Platform.runLater(() -> {
            if (result.isDone()) return;
            try {
                DefaultDownloadChooser.show(owner, download, result, windows);
            } catch (RuntimeException error) {
                result.completeExceptionally(error);
            }
        });
        return result;
    }

    private CompletableFuture<List<Path>> fileDialog(FileDialogRequest request, Object expectedAttachment,
            Object expectedFileRegistration) {
        CompletableFuture<List<Path>> result = request(expectedAttachment, expectedFileRegistration);
        if (result.isDone()) return result;
        Platform.runLater(() -> {
            if (result.isDone()) return;
            if (!attached || !fileDialogEnabled) { result.cancel(false); return; }
            try {
                result.complete(chooseFiles(request));
            } catch (RuntimeException error) {
                result.completeExceptionally(error);
            }
        });
        return result;
    }

    // FileChooser and DirectoryChooser have no public hide API; cancelling the future makes core ignore late selections.
    private List<Path> chooseFiles(FileDialogRequest request) {
        Window parent = owner.get();
        List<Path> chosen = new ArrayList<>();
        if (request.mode() == FileDialogRequest.Mode.OPEN_FOLDER) {
            DirectoryChooser chooser = new DirectoryChooser();
            if (!request.title().isBlank()) {
                chooser.setTitle(request.title());
            }
            if (!request.defaultPath().isBlank()) {
                File initial = new File(request.defaultPath());
                File directory = initial.isDirectory() ? initial : initial.getParentFile();
                if (directory != null && directory.isDirectory()) chooser.setInitialDirectory(directory);
            }
            File picked = chooser.showDialog(parent);
            if (picked != null) {
                chosen.add(picked.toPath());
            }
        } else {
            FileChooser chooser = new FileChooser();
            if (!request.title().isBlank()) {
                chooser.setTitle(request.title());
            }
            if (!request.defaultPath().isBlank()) {
                File initial = new File(request.defaultPath());
                File directory = initial.isDirectory() ? initial : initial.getParentFile();
                if (directory != null && directory.isDirectory()) {
                    chooser.setInitialDirectory(directory);
                }
                if (!initial.isDirectory()) chooser.setInitialFileName(initial.getName());
            }
            for (FileDialogRequest.Filter filter : request.filters()) {
                List<String> extensions = filter.extensionList();
                if (extensions.isEmpty()) {
                    continue;
                }
                List<String> patterns = new ArrayList<>(extensions.size());
                for (String extension : extensions) {
                    patterns.add("*." + extension);
                }
                String description = filter.description().isBlank()
                        ? filter.pattern() : filter.description();
                chooser.getExtensionFilters()
                        .add(new FileChooser.ExtensionFilter(description, patterns));
            }
            if (request.mode() == FileDialogRequest.Mode.SAVE) {
                File picked = chooser.showSaveDialog(parent);
                if (picked != null) {
                    chosen.add(picked.toPath());
                }
            } else if (request.mode().allowsMultiple()) {
                List<File> picked = chooser.showOpenMultipleDialog(parent);
                if (picked != null) {
                    for (File file : picked) {
                        chosen.add(file.toPath());
                    }
                }
            } else {
                File picked = chooser.showOpenDialog(parent);
                if (picked != null) {
                    chosen.add(picked.toPath());
                }
            }
        }
        return List.copyOf(chosen);
    }

    @Override public synchronized void close() {
        attached = false;
        attachment = null;
        fileRegistration = null;
        if (menu != null) menu.close();
        if (files != null) { files.close(); files = null; }
        if (dialogs != null) { dialogs.close(); dialogs = null; }
        if (downloads != null) { downloads.close(); downloads = null; }
        for (CompletableFuture<?> request : requests) request.cancel(false);
    }
}
