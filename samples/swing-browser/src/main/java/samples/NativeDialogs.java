package samples;

import io.vlinx.webview.Browser;
import io.vlinx.webview.browser.callback.OpenFileCallback;
import io.vlinx.webview.browser.callback.OpenFilesCallback;
import io.vlinx.webview.browser.callback.OpenFolderCallback;
import io.vlinx.webview.browser.callback.SaveFileCallback;
import io.vlinx.webview.browser.callback.StartDownloadCallback;
import java.awt.FileDialog;
import java.awt.Frame;
import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.swing.JFileChooser;
import javax.swing.SwingUtilities;

/**
 * Replaces web-triggered file dialogs with native OS dialogs.
 *
 * <p>{@code BrowserView} uses Swing's {@code JFileChooser} by default. This helper registers browser callbacks
 * backed by {@link FileDialog}, which displays the native Finder sheet on macOS and standard OS open/save dialogs
 * on Windows. Registered callbacks take precedence over {@code BrowserView}'s default handlers.
 *
 * <p>Callbacks are invoked on a background thread, so dialogs are shown on the Event Dispatch Thread. Once the user
 * confirms or cancels, invoke the corresponding method on {@code tell} ({@code tell.cancel()} on cancellation).
 * Each request must be answered exactly once.
 */
final class NativeDialogs {

    private NativeDialogs() {
    }

    static void install(Browser browser, Frame owner) {
        // <input type="file">
        browser.set(OpenFileCallback.class, (params, tell) -> SwingUtilities.invokeLater(() -> {
            List<Path> chosen = show(owner, "Choose File", FileDialog.LOAD, false,
                    params.suggestedDirectory(), "", params.acceptableExtensions());
            if (chosen.isEmpty()) tell.cancel();
            else tell.open(chosen.get(0));
        }));
        // <input type="file" multiple>
        browser.set(OpenFilesCallback.class, (params, tell) -> SwingUtilities.invokeLater(() -> {
            List<Path> chosen = show(owner, "Choose Files", FileDialog.LOAD, true,
                    "", "", params.acceptableExtensions());
            if (chosen.isEmpty()) tell.cancel();
            else tell.open(chosen.toArray(Path[]::new));
        }));
        // <input type="file" webkitdirectory>
        browser.set(OpenFolderCallback.class, (params, tell) -> SwingUtilities.invokeLater(() -> {
            Path folder = chooseFolder(owner, params.suggestedDirectory());
            if (folder == null) tell.cancel();
            else tell.open(folder);
        }));
        // Web "Save As" prompt (e.g. showSaveFilePicker)
        browser.set(SaveFileCallback.class, (params, tell) -> SwingUtilities.invokeLater(() -> {
            List<Path> chosen = show(owner, "Save", FileDialog.SAVE, false,
                    params.suggestedDirectory(), params.suggestedFileName(), List.of());
            if (chosen.isEmpty()) tell.cancel();
            else tell.save(chosen.get(0));
        }));
        // Download: ask where to save the file
        browser.set(StartDownloadCallback.class, (params, tell) -> SwingUtilities.invokeLater(() -> {
            String name = params.download().target().suggestedFileName();
            String downloads = Path.of(System.getProperty("user.home"), "Downloads").toString();
            List<Path> chosen = show(owner, "Save Download", FileDialog.SAVE, false, downloads, name, List.of());
            if (chosen.isEmpty()) tell.cancel();
            else tell.download(chosen.get(0));
        }));
    }

    /** Shows a native open/save dialog and returns the selected files (empty if cancelled). Must run on the EDT. */
    private static List<Path> show(Frame owner, String title, int mode, boolean multiple,
                                   String directory, String fileName, List<String> extensions) {
        FileDialog dialog = new FileDialog(owner, title, mode);
        dialog.setMultipleMode(multiple);
        if (directory != null && !directory.isBlank()) dialog.setDirectory(directory);
        if (fileName != null && !fileName.isBlank()) dialog.setFile(fileName);
        if (!extensions.isEmpty()) {
            // Filter by extensions when the page specifies accept=".png,.jpg", etc.
            dialog.setFilenameFilter((dir, name) -> extensions.stream()
                    .anyMatch(ext -> name.toLowerCase(Locale.ROOT).endsWith("." + ext.toLowerCase(Locale.ROOT))));
        }
        dialog.setVisible(true); // Modal: blocks until the user confirms or cancels
        List<Path> chosen = new ArrayList<>();
        for (File file : dialog.getFiles()) chosen.add(file.toPath());
        return chosen;
    }

    /** Selects a folder. macOS supports directory selection via FileDialog; Windows and Linux fall back to JFileChooser. */
    private static Path chooseFolder(Frame owner, String directory) {
        if (System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("mac")) {
            System.setProperty("apple.awt.fileDialogForDirectories", "true");
            try {
                List<Path> chosen = show(owner, "Choose Folder", FileDialog.LOAD, false, directory, "", List.of());
                return chosen.isEmpty() ? null : chosen.get(0);
            } finally {
                System.clearProperty("apple.awt.fileDialogForDirectories");
            }
        }
        JFileChooser chooser = new JFileChooser(directory == null || directory.isBlank() ? null : directory);
        chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        return chooser.showOpenDialog(owner) == JFileChooser.APPROVE_OPTION ? chooser.getSelectedFile().toPath() : null;
    }
}
