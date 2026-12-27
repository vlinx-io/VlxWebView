package io.vlinx.webview.javafx.callback;

import io.vlinx.webview.javafx.BrowserView;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import javafx.application.Platform;
import javafx.geometry.Rectangle2D;
import javafx.scene.Node;
import javafx.scene.control.Alert;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.stage.Screen;
import javafx.stage.Window;

/** Modal dialog helpers shared by default callbacks: shown on the JavaFX thread, placed on a secondary screen if available, and owned by the view's window. */
final class Dialogs {

    /**
     * Shows a dialog with the specified buttons and waits for user selection. Returns the index of the clicked button,
     * or -1 if the dialog window is dismissed directly. The first button is the default button, and the last button acts as cancel.
     */
    static int choose(BrowserView view, String title, String message, Node content, List<String> buttons) {
        AtomicInteger chosen = new AtomicInteger(-1);
        Runnable show = () -> {
            Alert alert = new Alert(Alert.AlertType.NONE);
            alert.setTitle(title);
            alert.setHeaderText(null);
            alert.setContentText(message);
            if (content != null) alert.getDialogPane().setContent(content);
            alert.getDialogPane().setId("vlx-webview-default-dialog");
            ButtonType[] types = new ButtonType[buttons.size()];
            for (int i = 0; i < buttons.size(); i++) {
                ButtonBar.ButtonData data = i == 0 ? ButtonBar.ButtonData.OK_DONE
                        : i == buttons.size() - 1 ? ButtonBar.ButtonData.CANCEL_CLOSE : ButtonBar.ButtonData.OTHER;
                types[i] = new ButtonType(buttons.get(i), data);
            }
            alert.getButtonTypes().setAll(types);
            Window owner = view.getScene() == null ? null : view.getScene().getWindow();
            if (owner != null) alert.initOwner(owner);
            alert.setOnShown(event -> position(alert));
            Optional<ButtonType> answer = alert.showAndWait();
            for (int i = 0; i < types.length; i++) {
                if (answer.isPresent() && answer.get() == types[i]) chosen.set(i);
            }
        };
        if (Platform.isFxApplicationThread()) {
            show.run();
        } else {
            CountDownLatch done = new CountDownLatch(1);
            Platform.runLater(() -> {
                try {
                    show.run();
                } finally {
                    done.countDown();
                }
            });
            try {
                done.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return -1;
            }
        }
        return chosen.get();
    }

    /**
     * Shows a color chooser dialog ({@link javafx.scene.control.ColorPicker} with OK and Cancel buttons) and waits for selection.
     * Returns the selected color, or {@code null} if canceled or dismissed. Runs control construction on the JavaFX thread.
     */
    static javafx.scene.paint.Color chooseColor(BrowserView view, String title, javafx.scene.paint.Color initial) {
        java.util.concurrent.atomic.AtomicReference<javafx.scene.paint.Color> chosen = new java.util.concurrent.atomic.AtomicReference<>();
        Runnable show = () -> {
            javafx.scene.control.ColorPicker picker = new javafx.scene.control.ColorPicker(initial);
            picker.setId("vlx-webview-color-picker");
            if (choose(view, title, null, picker, List.of("OK", "Cancel")) == 0) chosen.set(picker.getValue());
        };
        if (Platform.isFxApplicationThread()) {
            show.run();
        } else {
            CountDownLatch done = new CountDownLatch(1);
            Platform.runLater(() -> {
                try {
                    show.run();
                } finally {
                    done.countDown();
                }
            });
            try {
                done.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            }
        }
        return chosen.get();
    }

    /** Centers the alert on a secondary screen if available, otherwise on the primary screen. */
    private static void position(Alert alert) {
        Screen target = Screen.getPrimary();
        for (Screen screen : Screen.getScreens()) {
            if (!screen.equals(Screen.getPrimary())) {
                target = screen;
                break;
            }
        }
        Rectangle2D bounds = target.getVisualBounds();
        alert.setX(bounds.getMinX() + (bounds.getWidth() - alert.getWidth()) / 2);
        alert.setY(bounds.getMinY() + (bounds.getHeight() - alert.getHeight()) / 2);
    }

    private Dialogs() {
    }
}
