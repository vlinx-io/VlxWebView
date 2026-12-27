package io.vlinx.webview.swing;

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

import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Dialog;
import java.awt.FileDialog;
import java.awt.Frame;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.Window;
import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/** Default presentation callbacks. Authoritative requests and timeouts are managed by core; the component only retains windows awaiting disposal. */
final class DefaultCallbacks implements AutoCloseable {
    private final Browser browser;
    private final JsDialogs jsDialogs;
    private final Downloads downloadService;
    private final Component parent;
    private final Map<CompletableFuture<?>, Window> windows = new ConcurrentHashMap<>();
    private final java.util.Set<CompletableFuture<?>> requests = ConcurrentHashMap.newKeySet();
    private HandlerRegistration dialogs;
    private HandlerRegistration downloads;
    private HandlerRegistration files;
    private DefaultContextMenuPresenter menu;
    private volatile boolean attached;
    // Each registration captures an independent generation so revoked handlers cannot create new UI.
    private Object attachment = null;
    private Object fileRegistration;
    private volatile boolean fileDialogEnabled = true;
    private volatile CompletableFuture<Void> ready = CompletableFuture.completedFuture(null);

    DefaultCallbacks(Browser browser, Component parent) {
        this(browser, browser.jsDialogs(), browser.downloads(), parent);
    }

    DefaultCallbacks(JsDialogs jsDialogs, Downloads downloadService, Component parent) {
        this(null, jsDialogs, downloadService, parent);
    }

    private DefaultCallbacks(Browser browser, JsDialogs jsDialogs, Downloads downloadService, Component parent) {
        this.browser = browser;
        this.jsDialogs = jsDialogs;
        this.downloadService = downloadService;
        this.parent = parent;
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
            java.awt.Point> toComponent) {
        if (browser == null) return;
        if (menu != null) menu.close();
        menu = new DefaultContextMenuPresenter(browser.contextMenu(), parent, toComponent);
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
            SwingUtilities.invokeLater(() -> {
                Window window = windows.remove(result);
                if (window != null) window.dispose();
            });
        });
        return result;
    }

    private CompletableFuture<JsDialogResponse> dialog(JsDialogRequest request, Object expectedAttachment) {
        CompletableFuture<JsDialogResponse> result = request(expectedAttachment, null);
        if (result.isDone()) return result;
        SwingUtilities.invokeLater(() -> {
            if (result.isDone()) return;
            try {
                boolean alert = request.type() == JsDialogType.ALERT;
                boolean leave = request.type() == JsDialogType.BEFORE_UNLOAD;
                Object[] options = alert ? new Object[]{"OK"}
                        : leave ? new Object[]{"Leave Page", "Stay on Page"} : new Object[]{"OK", "Cancel"};
                JOptionPane pane = new JOptionPane(request.message(), JOptionPane.QUESTION_MESSAGE,
                        alert ? JOptionPane.DEFAULT_OPTION : JOptionPane.OK_CANCEL_OPTION,
                        null, options, options[0]);
                if (request.type() == JsDialogType.PROMPT) {
                    pane.setWantsInput(true);
                    pane.setInitialSelectionValue(request.defaultText());
                }
                JDialog window = pane.createDialog(parent, leave ? "Leave this page?" : "Page Message");
                windows.put(result, window);
                position(window);
                if (result.isDone()) { window.dispose(); return; }
                window.setVisible(true);
                boolean accepted = options[0].equals(pane.getValue());
                JsDialogResponse response = !accepted ? JsDialogResponse.cancel()
                        : request.type() == JsDialogType.PROMPT
                        ? JsDialogResponse.ok(String.valueOf(pane.getInputValue())) : JsDialogResponse.ok();
                result.complete(response);
            } catch (RuntimeException error) {
                result.completeExceptionally(error);
            }
        });
        return result;
    }

    private CompletableFuture<DownloadDecision> download(Download download, Object expectedAttachment) {
        CompletableFuture<DownloadDecision> result = request(expectedAttachment, null);
        if (result.isDone()) return result;
        SwingUtilities.invokeLater(() -> {
            if (result.isDone()) return;
            try {
                DefaultDownloadChooser.show(parent, download, result, windows, DefaultCallbacks::position);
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
        SwingUtilities.invokeLater(() -> {
            if (result.isDone()) return;
            if (!attached || !fileDialogEnabled) { result.cancel(false); return; }
            try {
                List<Path> chosen = request.mode() == FileDialogRequest.Mode.OPEN_FOLDER && !IS_MAC
                        ? chooseFolder(request, result) : chooseWithSystem(request, result);
                result.complete(List.copyOf(chosen));
            } catch (RuntimeException error) {
                result.completeExceptionally(error);
            }
        });
        return result;
    }

    private static final boolean IS_MAC =
            System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("mac");

    private static final boolean IS_WINDOWS =
            System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");

    /** Native system file dialog. */
    private List<Path> chooseWithSystem(FileDialogRequest request, CompletableFuture<List<Path>> result) {
        boolean save = request.mode() == FileDialogRequest.Mode.SAVE;
        boolean folder = request.mode() == FileDialogRequest.Mode.OPEN_FOLDER;
        String title = request.title().isBlank() ? (save ? "Save" : "Open") : request.title();
        int mode = save ? FileDialog.SAVE : FileDialog.LOAD;

        Window owner = SwingUtilities.getWindowAncestor(parent);
        FileDialog dialog = owner instanceof Dialog parent
                ? new FileDialog(parent, title, mode)
                : new FileDialog(owner instanceof Frame parent ? parent : null, title, mode);
        dialog.setMultipleMode(request.mode().allowsMultiple());
        windows.put(result, dialog);
        position(dialog);

        if (!request.defaultPath().isBlank()) {
            File initial = new File(request.defaultPath());
            if (initial.isDirectory()) {
                dialog.setDirectory(initial.getPath());
            } else {
                if (initial.getParent() != null) {
                    dialog.setDirectory(initial.getParent());
                }
                dialog.setFile(initial.getName());
            }
        }

        List<String> extensions = new ArrayList<>();
        for (FileDialogRequest.Filter filter : request.filters()) {
            extensions.addAll(filter.extensionList());
        }
        if (!extensions.isEmpty() && !save) {
            // macOS and Linux use a filename filter; Windows uses a filename wildcard.
            dialog.setFilenameFilter((dir, name) -> {
                String lower = name.toLowerCase(Locale.ROOT);
                return extensions.stream().anyMatch(ext -> lower.endsWith("." + ext.toLowerCase(Locale.ROOT)))
                        || new File(dir, name).isDirectory();
            });
            // The wildcard uses the filename field, so set it only when no filename is pre-populated.
            if (IS_WINDOWS && dialog.getFile() == null) {
                dialog.setFile(String.join(";", extensions.stream().map(ext -> "*." + ext).toList()));
            }
        }

        // This property is process-wide; restore the previous value rather than clearing any caller setting.
        String folderProperty = "apple.awt.fileDialogForDirectories";
        String previousFolderSetting = System.getProperty(folderProperty);
        if (folder) {
            System.setProperty(folderProperty, "true");
        }
        try {
            if (result.isDone()) return List.of();
            dialog.setVisible(true);
            List<Path> chosen = new ArrayList<>();
            for (File file : dialog.getFiles()) chosen.add(file.toPath());
            return chosen;
        } finally {
            dialog.dispose();
            if (folder) {
                if (previousFolderSetting == null) System.clearProperty(folderProperty);
                else System.setProperty(folderProperty, previousFolderSetting);
            }
        }
    }

    private List<Path> chooseFolder(FileDialogRequest request, CompletableFuture<List<Path>> result) {
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle(request.title().isBlank() ? "Open Folder" : request.title());
        if (!request.defaultPath().isBlank()) chooser.setCurrentDirectory(new File(request.defaultPath()));
        chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        Window owner = SwingUtilities.getWindowAncestor(parent);
        JDialog window = new JDialog(owner, chooser.getDialogTitle(), Dialog.ModalityType.APPLICATION_MODAL);
        window.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
        window.setContentPane(chooser);
        List<Path> chosen = new ArrayList<>();
        chooser.addActionListener(event -> {
            if (JFileChooser.APPROVE_SELECTION.equals(event.getActionCommand()) && chooser.getSelectedFile() != null) {
                chosen.add(chooser.getSelectedFile().toPath());
            }
            window.dispose();
        });
        window.pack();
        position(window);
        windows.put(result, window);
        try {
            if (!result.isDone()) window.setVisible(true);
            return chosen;
        } finally {
            window.dispose();
        }
    }

    private static void position(Window window) {
        GraphicsEnvironment environment = GraphicsEnvironment.getLocalGraphicsEnvironment();
        GraphicsDevice primary = environment.getDefaultScreenDevice();
        GraphicsDevice target = primary;
        for (GraphicsDevice device : environment.getScreenDevices()) {
            if (device != primary) { target = device; break; }
        }
        Rectangle bounds = target.getDefaultConfiguration().getBounds();
        window.setLocation(bounds.x + (bounds.width - window.getWidth()) / 2,
                bounds.y + (bounds.height - window.getHeight()) / 2);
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
