package io.vlinx.webview.swt;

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
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.FileDialog;
import org.eclipse.swt.widgets.DirectoryDialog;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Monitor;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Text;

import java.nio.file.Path;
import java.util.Map;
import java.util.List;
import java.util.ArrayList;
import java.nio.file.Files;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/** Default SWT UI callbacks; request lifecycle is managed by core and dialog Shells are disposed on cancellation. */
final class DefaultCallbacks implements AutoCloseable {
    private final Browser browser;
    private final JsDialogs jsDialogs;
    private final Downloads downloadService;
    private final Display display;
    private final Supplier<Shell> owner;
    private final Map<CompletableFuture<?>, Shell> windows = new ConcurrentHashMap<>();
    private final java.util.Set<CompletableFuture<?>> requests = ConcurrentHashMap.newKeySet();
    private final HandlerRegistration dialogs;
    private final HandlerRegistration downloads;
    private HandlerRegistration files;
    private DefaultContextMenuPresenter menu;
    private volatile boolean attached = true;
    // Each registration captures a distinct generation token so revoked handlers cannot open new dialogs.
    private Object attachment = new Object();
    private Object fileRegistration;
    private volatile boolean fileDialogEnabled = true;
    private volatile CompletableFuture<Void> ready;

    DefaultCallbacks(Browser browser, Display display, Supplier<Shell> owner) {
        this(browser, browser.jsDialogs(), browser.downloads(), display, owner);
    }

    DefaultCallbacks(JsDialogs jsDialogs, Downloads downloadService, Display display, Supplier<Shell> owner) {
        this(null, jsDialogs, downloadService, display, owner);
    }

    private DefaultCallbacks(Browser browser, JsDialogs jsDialogs, Downloads downloadService, Display display, Supplier<Shell> owner) {
        this.browser = browser;
        this.jsDialogs = jsDialogs;
        this.downloadService = downloadService;
        this.display = display;
        this.owner = owner;
        Object currentAttachment = attachment;
        dialogs = jsDialogs.registerDefaultHandler(this, request -> dialog(request, currentAttachment));
        downloads = downloadService.registerDefaultHandler(this, request -> download(request, currentAttachment));
        registerFiles();
        updateReady();
    }

    CompletableFuture<Void> ready() { return ready; }

    synchronized void configureContextMenu(org.eclipse.swt.widgets.Control parent,
            java.util.function.Function<io.vlinx.webview.ui.Point, org.eclipse.swt.graphics.Point> toScreen) {
        if (browser == null) return;
        if (menu != null) menu.close();
        menu = new DefaultContextMenuPresenter(browser.contextMenu(), parent, toScreen);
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
        ready = CompletableFuture.allOf(dialogs.ready(), downloads.ready(),
                files == null ? CompletableFuture.completedFuture(null) : files.ready(),
                menu == null ? CompletableFuture.completedFuture(null) : menu.ready());
    }

    private void schedule(Runnable action) {
        if (!display.isDisposed()) display.asyncExec(action);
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
            schedule(() -> {
                Shell window = windows.remove(result);
                if (window != null && !window.isDisposed()) window.dispose();
            });
        });
        return result;
    }

    private CompletableFuture<JsDialogResponse> dialog(JsDialogRequest request, Object expectedAttachment) {
        CompletableFuture<JsDialogResponse> result = request(expectedAttachment, null);
        if (result.isDone()) return result;
        schedule(() -> {
            if (result.isDone()) return;
            try {
                Shell parent = owner.get();
                if (parent == null || parent.isDisposed()) { result.cancel(false); return; }
                Shell window = new Shell(parent, SWT.DIALOG_TRIM | SWT.APPLICATION_MODAL);
                windows.put(result, window);
                window.setText(request.type() == JsDialogType.BEFORE_UNLOAD ? "Leave this page?" : "Page Message");
                GridLayout layout = new GridLayout(2, true);
                layout.marginWidth = 16;
                layout.marginHeight = 16;
                layout.horizontalSpacing = 12;
                layout.verticalSpacing = 12;
                window.setLayout(layout);
                Label message = new Label(window, SWT.WRAP);
                message.setText(request.message());
                GridData messageLayout = new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1);
                messageLayout.widthHint = 380;
                message.setLayoutData(messageLayout);
                Text input;
                if (request.type() == JsDialogType.PROMPT) {
                    input = new Text(window, SWT.BORDER);
                    input.setText(request.defaultText());
                    input.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
                    input.selectAll();
                } else input = null;
                Button accept = new Button(window, SWT.PUSH);
                accept.setText(request.type() == JsDialogType.BEFORE_UNLOAD ? "Leave" : "OK");
                accept.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
                accept.addListener(SWT.Selection, event -> result.complete(input == null
                        ? JsDialogResponse.ok() : JsDialogResponse.ok(input.getText())));
                window.setDefaultButton(accept);
                if (request.type() != JsDialogType.ALERT) {
                    Button cancel = new Button(window, SWT.PUSH);
                    cancel.setText(request.type() == JsDialogType.BEFORE_UNLOAD ? "Stay" : "Cancel");
                    cancel.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
                    cancel.addListener(SWT.Selection, event -> result.complete(JsDialogResponse.cancel()));
                }
                window.addListener(SWT.Close, event -> result.complete(JsDialogResponse.cancel()));
                window.addListener(SWT.Dispose, event -> result.complete(JsDialogResponse.cancel()));
                window.pack();
                Monitor target = display.getPrimaryMonitor();
                for (Monitor monitor : display.getMonitors()) {
                    if (!monitor.equals(display.getPrimaryMonitor())) { target = monitor; break; }
                }
                Rectangle bounds = target.getClientArea();
                Rectangle size = window.getBounds();
                window.setLocation(bounds.x + (bounds.width - size.width) / 2,
                        bounds.y + (bounds.height - size.height) / 2);
                if (result.isDone()) { window.dispose(); return; }
                window.open();
                if (input != null) input.setFocus();
            } catch (RuntimeException error) {
                result.completeExceptionally(error);
            }
        });
        return result;
    }

    private CompletableFuture<DownloadDecision> download(Download download, Object expectedAttachment) {
        CompletableFuture<DownloadDecision> result = request(expectedAttachment, null);
        if (result.isDone()) return result;
        schedule(() -> {
            if (result.isDone()) return;
            try {
                Shell parent = owner.get();
                if (parent == null || parent.isDisposed()) { result.cancel(false); return; }
                FileDialog chooser = new FileDialog(parent, SWT.SAVE);
                chooser.setText("Save Downloaded File");
                chooser.setFileName(download.target().suggestedFileName());
                chooser.setOverwrite(true);
                String file = chooser.open();
                result.complete(file == null ? DownloadDecision.cancel() : DownloadDecision.saveTo(Path.of(file)));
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
        if (display.isDisposed()) { result.cancel(false); return result; }
        try {
            schedule(() -> {
                if (result.isDone()) return;
                if (!attached || !fileDialogEnabled) { result.cancel(false); return; }
                try {
                    Shell parent = owner.get();
                    if (parent == null || parent.isDisposed()) { result.cancel(false); return; }
                    result.complete(chooseFiles(request, parent));
                } catch (RuntimeException error) {
                    result.completeExceptionally(error);
                }
            });
        } catch (RuntimeException error) {
            result.completeExceptionally(error);
        }
        return result;
    }

    // Native SWT file/directory choosers have no programmatic hide API; cancelling the future ensures core ignores late selections.
    private List<Path> chooseFiles(FileDialogRequest request, Shell parent) {
        List<Path> chosen = new ArrayList<>();
        if (request.mode() == FileDialogRequest.Mode.OPEN_FOLDER) {
            DirectoryDialog dialog = new DirectoryDialog(parent);
            if (!request.title().isBlank()) {
                dialog.setText(request.title());
            }
            if (!request.defaultPath().isBlank()) {
                Path initial = Path.of(request.defaultPath());
                Path directory = Files.isDirectory(initial) ? initial : initial.getParent();
                if (directory != null) dialog.setFilterPath(directory.toString());
            }
            String picked = dialog.open();
            if (picked != null) {
                chosen.add(Path.of(picked));
            }
        } else {
            int style = switch (request.mode()) {
                case SAVE -> SWT.SAVE;
                case OPEN_MULTIPLE -> SWT.OPEN | SWT.MULTI;
                default -> SWT.OPEN;
            };
            FileDialog dialog = new FileDialog(parent, style);
            if (!request.title().isBlank()) {
                dialog.setText(request.title());
            }
            if (!request.defaultPath().isBlank()) {
                Path initial = Path.of(request.defaultPath());
                if (Files.isDirectory(initial)) {
                    dialog.setFilterPath(initial.toString());
                } else {
                    if (initial.getParent() != null) dialog.setFilterPath(initial.getParent().toString());
                    if (initial.getFileName() != null) dialog.setFileName(initial.getFileName().toString());
                }
            }
            List<String> names = new ArrayList<>();
            List<String> patterns = new ArrayList<>();
            for (FileDialogRequest.Filter filter : request.filters()) {
                List<String> extensions = filter.extensionList();
                if (extensions.isEmpty()) {
                    continue;
                }
                StringBuilder joined = new StringBuilder();
                for (String extension : extensions) {
                    if (joined.length() > 0) {
                        joined.append(';');
                    }
                    joined.append("*.").append(extension);
                }
                patterns.add(joined.toString());
                names.add(filter.description().isBlank() ? filter.pattern() : filter.description());
            }
            if (!patterns.isEmpty()) {
                dialog.setFilterExtensions(patterns.toArray(new String[0]));
                dialog.setFilterNames(names.toArray(new String[0]));
            }
            String picked = dialog.open();
            if (picked != null) {
                if ((style & SWT.MULTI) != 0) {
                    Path directory = Path.of(dialog.getFilterPath());
                    for (String name : dialog.getFileNames()) {
                        chosen.add(directory.resolve(name));
                    }
                } else {
                    chosen.add(Path.of(picked));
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
        dialogs.close();
        downloads.close();
        for (CompletableFuture<?> request : requests) request.cancel(false);
    }
}
