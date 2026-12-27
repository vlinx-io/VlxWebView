package io.vlinx.webview.swing;

import io.vlinx.webview.download.Download;
import io.vlinx.webview.download.DownloadDecision;
import javax.swing.JDialog;
import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Dialog;
import java.awt.FileDialog;
import java.awt.Frame;
import java.awt.Window;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/** Default download chooser on the EDT; allows reselection after warnings and rejects late selections on revoked requests. */
final class DefaultDownloadChooser {
    private DefaultDownloadChooser() {}

    static void show(Component parent, Download download, CompletableFuture<DownloadDecision> result,
            Map<CompletableFuture<?>, Window> windows, Consumer<Window> position) {
        if (result.isDone()) return;
        Path chosen = DownloadTargetSelection.choose(
                () -> choose(parent, download.target().suggestedFileName(), result, windows, position),
                (path, warning) -> warn(parent, warning, result, windows, position), result::isDone);
        if (!result.isDone()) result.complete(chosen == null ? DownloadDecision.cancel() : DownloadDecision.saveTo(chosen));
    }

    private static Path choose(Component parent, String suggested, CompletableFuture<?> result,
            Map<CompletableFuture<?>, Window> windows, Consumer<Window> position) {
        if (result.isDone()) return null;
        Window owner = SwingUtilities.getWindowAncestor(parent);
        FileDialog chooser = owner instanceof Dialog dialog
                ? new FileDialog(dialog, "Save Downloaded File", FileDialog.SAVE)
                : new FileDialog(owner instanceof Frame frame ? frame : null, "Save Downloaded File", FileDialog.SAVE);
        try {
            chooser.setFile(suggested);
            windows.put(result, chooser);
            position.accept(chooser);
            if (result.isDone()) return null;
            chooser.setVisible(true);
            String name = chooser.getFile();
            return result.isDone() || name == null ? null : Path.of(chooser.getDirectory(), name);
        } finally {
            windows.remove(result, chooser);
            chooser.dispose();
        }
    }

    private static DownloadTargetSelection.Decision warn(Component parent, DownloadTargetSelection.Warning warning,
            CompletableFuture<?> result, Map<CompletableFuture<?>, Window> windows, Consumer<Window> position) {
        if (result.isDone()) return DownloadTargetSelection.Decision.CANCEL;
        boolean exists = warning == DownloadTargetSelection.Warning.EXISTING_FILE;
        Object[] options = exists ? new Object[]{"Overwrite", "Choose Again", "Cancel"} : new Object[]{"Choose Again", "Cancel"};
        JOptionPane pane = new JOptionPane(exists ? "The target file already exists." : "Cannot write to the selected directory. Please choose another location.",
                JOptionPane.WARNING_MESSAGE, JOptionPane.DEFAULT_OPTION, null, options, options[0]);
        JDialog dialog = pane.createDialog(parent, "Download Target");
        try {
            windows.put(result, dialog);
            position.accept(dialog);
            if (result.isDone()) return DownloadTargetSelection.Decision.CANCEL;
            dialog.setVisible(true);
            if (result.isDone()) return DownloadTargetSelection.Decision.CANCEL;
            Object selected = pane.getValue();
            if (exists && "Overwrite".equals(selected)) return DownloadTargetSelection.Decision.OVERWRITE;
            return "Choose Again".equals(selected) ? DownloadTargetSelection.Decision.RESELECT : DownloadTargetSelection.Decision.CANCEL;
        } finally {
            windows.remove(result, dialog);
            dialog.dispose();
        }
    }
}
