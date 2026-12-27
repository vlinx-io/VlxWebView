package io.vlinx.webview.javafx;

import io.vlinx.webview.download.Download;
import io.vlinx.webview.download.DownloadDecision;
import javafx.geometry.Rectangle2D;
import javafx.scene.control.Alert;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.stage.FileChooser;
import javafx.stage.Screen;
import javafx.stage.Window;
import java.io.File;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/** Default download target chooser on the FX application thread; late returns from native choosers must not accept revoked requests. */
final class DefaultDownloadChooser {
    private DefaultDownloadChooser() {}

    static void show(Supplier<Window> owner, Download download, CompletableFuture<DownloadDecision> result,
            Map<CompletableFuture<?>, Dialog<?>> windows) {
        if (result.isDone()) return;
        Path chosen = DownloadTargetSelection.choose(() -> {
            if (result.isDone()) return null;
            FileChooser chooser = new FileChooser();
            chooser.setTitle("Save Downloaded File");
            chooser.setInitialFileName(download.target().suggestedFileName());
            File selected = chooser.showSaveDialog(owner.get());
            return result.isDone() || selected == null ? null : selected.toPath();
        }, (path, warning) -> warn(owner, warning, result, windows), result::isDone);
        if (!result.isDone()) result.complete(chosen == null ? DownloadDecision.cancel() : DownloadDecision.saveTo(chosen));
    }

    private static DownloadTargetSelection.Decision warn(Supplier<Window> owner, DownloadTargetSelection.Warning warning,
            CompletableFuture<?> result, Map<CompletableFuture<?>, Dialog<?>> windows) {
        if (result.isDone()) return DownloadTargetSelection.Decision.CANCEL;
        boolean exists = warning == DownloadTargetSelection.Warning.EXISTING_FILE;
        ButtonType overwrite = new ButtonType("Overwrite", ButtonBar.ButtonData.OK_DONE);
        ButtonType reselect = new ButtonType("Choose Another", ButtonBar.ButtonData.OTHER);
        ButtonType cancel = new ButtonType("Cancel", ButtonBar.ButtonData.CANCEL_CLOSE);
        Alert dialog = new Alert(Alert.AlertType.WARNING,
                exists ? "The target file already exists." : "Cannot write to the selected directory. Please choose another location.",
                exists ? new ButtonType[]{overwrite, reselect, cancel} : new ButtonType[]{reselect, cancel});
        try {
            dialog.setTitle("Download Target");
            dialog.setHeaderText(null);
            Window parent = owner.get();
            if (parent != null) dialog.initOwner(parent);
            Screen screen = Screen.getScreens().stream().filter(candidate -> candidate != Screen.getPrimary())
                    .findFirst().orElse(Screen.getPrimary());
            Rectangle2D bounds = screen.getVisualBounds();
            dialog.setX(bounds.getMinX() + Math.max(0, (bounds.getWidth() - 400) / 2));
            dialog.setY(bounds.getMinY() + Math.max(0, (bounds.getHeight() - 200) / 2));
            windows.put(result, dialog);
            if (result.isDone()) return DownloadTargetSelection.Decision.CANCEL;
            ButtonType selected = dialog.showAndWait().orElse(cancel);
            if (result.isDone()) return DownloadTargetSelection.Decision.CANCEL;
            if (exists && selected == overwrite) return DownloadTargetSelection.Decision.OVERWRITE;
            return selected == reselect ? DownloadTargetSelection.Decision.RESELECT : DownloadTargetSelection.Decision.CANCEL;
        } finally {
            windows.remove(result, dialog);
            dialog.close();
        }
    }
}
