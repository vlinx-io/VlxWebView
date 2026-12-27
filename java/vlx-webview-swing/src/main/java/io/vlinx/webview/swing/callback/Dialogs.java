package io.vlinx.webview.swing.callback;

import io.vlinx.webview.swing.BrowserView;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.Window;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JDialog;
import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;

/** Modal dialogs shared by default callbacks: shown on the Swing EDT, centered on a secondary screen if available, and owned by the view's window. */
final class Dialogs {

    /**
     * Shows a modal dialog with the given buttons and waits for user interaction. Returns the index of the clicked
     * button, or {@code -1} if the window is closed directly.
     * May be called from a callback thread or directly on the Swing EDT.
     */
    static int choose(BrowserView view, String title, Object message, String[] buttons, int messageType) {
        AtomicReference<Integer> chosen = new AtomicReference<>(-1);
        Runnable show = () -> {
            JOptionPane pane = new JOptionPane(message, messageType, JOptionPane.DEFAULT_OPTION, null, buttons, buttons[0]);
            Window owner = SwingUtilities.getWindowAncestor(view);
            JDialog dialog = pane.createDialog(owner, title);
            dialog.setName("vlx-webview-default-dialog");
            position(dialog);
            dialog.setVisible(true);
            Object value = pane.getValue();
            for (int i = 0; i < buttons.length; i++) {
                if (buttons[i].equals(value)) chosen.set(i);
            }
            dialog.dispose();
        };
        if (SwingUtilities.isEventDispatchThread()) {
            show.run();
        } else {
            try {
                SwingUtilities.invokeAndWait(show);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return -1;
            } catch (java.lang.reflect.InvocationTargetException e) {
                return -1;
            }
        }
        return chosen.get();
    }

    /**
     * Shows a Swing color chooser ({@link javax.swing.JColorChooser} with OK and Cancel buttons) and waits for user
     * selection. Returns the chosen color, or {@code null} if canceled or closed.
     */
    static java.awt.Color chooseColor(BrowserView view, String title, java.awt.Color initial) {
        AtomicReference<java.awt.Color> chosen = new AtomicReference<>();
        Runnable show = () -> {
            javax.swing.JColorChooser chooser = new javax.swing.JColorChooser(initial);
            String ok = javax.swing.UIManager.getString("ColorChooser.okText");
            String cancel = javax.swing.UIManager.getString("ColorChooser.cancelText");
            String[] buttons = {ok == null ? "OK" : ok, cancel == null ? "Cancel" : cancel};
            JOptionPane pane = new JOptionPane(chooser, JOptionPane.PLAIN_MESSAGE, JOptionPane.DEFAULT_OPTION, null, buttons, buttons[0]);
            JDialog dialog = pane.createDialog(SwingUtilities.getWindowAncestor(view), title);
            dialog.setName("vlx-webview-default-dialog");
            position(dialog);
            dialog.setVisible(true);
            if (buttons[0].equals(pane.getValue())) chosen.set(chooser.getColor());
            dialog.dispose();
        };
        if (SwingUtilities.isEventDispatchThread()) {
            show.run();
        } else {
            try {
                SwingUtilities.invokeAndWait(show);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            } catch (java.lang.reflect.InvocationTargetException e) {
                return null;
            }
        }
        return chosen.get();
    }

    /** Selects a single directory using a directories-only open dialog. Returns the selected directory, or {@code null} if canceled. */
    static java.nio.file.Path chooseFolder(BrowserView view, String title, String directory) {
        DIRECTORIES.set(true);
        try {
            java.util.List<java.nio.file.Path> chosen = chooseFiles(view, title, false, false, directory, "", java.util.List.of(), "", true);
            return chosen.isEmpty() ? null : chosen.get(0);
        } finally {
            DIRECTORIES.set(false);
        }
    }

    /** Flag passed from {@code chooseFolder} to {@code chooseFiles} for directories-only mode; global because the chooser is constructed on the EDT rather than the calling thread. */
    private static final java.util.concurrent.atomic.AtomicBoolean DIRECTORIES = new java.util.concurrent.atomic.AtomicBoolean();

    /**
     * Shows a Swing file chooser and waits for user selection. Returns the selected paths, or an empty list if
     * canceled or closed directly.
     *
     * @param save       {@code true} for a save dialog
     * @param multiple   whether multi-selection is enabled
     * @param directory  initial directory, or empty string for the default
     * @param fileName   pre-filled file name (for save dialogs), or empty string for none
     * @param extensions acceptable extensions without leading dots, or empty list for no filter
     * @param acceptAll  whether to include the "All Files" filter in addition to the extension filter
     */

    static java.util.List<java.nio.file.Path> chooseFiles(BrowserView view, String title, boolean save, boolean multiple,
                                                          String directory, String fileName, java.util.List<String> extensions,
                                                          String description, boolean acceptAll) {
        java.util.List<java.nio.file.Path> chosen = new java.util.ArrayList<>();
        Runnable show = () -> {
            javax.swing.JFileChooser chooser = new javax.swing.JFileChooser();
            chooser.setDialogType(save ? javax.swing.JFileChooser.SAVE_DIALOG : javax.swing.JFileChooser.OPEN_DIALOG);
            if (DIRECTORIES.get()) chooser.setFileSelectionMode(javax.swing.JFileChooser.DIRECTORIES_ONLY);
            chooser.setMultiSelectionEnabled(multiple);
            if (!directory.isBlank()) chooser.setCurrentDirectory(new java.io.File(directory));
            if (!fileName.isBlank()) chooser.setSelectedFile(new java.io.File(chooser.getCurrentDirectory(), fileName));
            if (!extensions.isEmpty()) {
                String label = description.isBlank() ? String.join(", ", extensions.stream().map(e -> "*." + e).toList()) : description;
                chooser.setFileFilter(new javax.swing.filechooser.FileNameExtensionFilter(label, extensions.toArray(String[]::new)));
                chooser.setAcceptAllFileFilterUsed(acceptAll);
            }
            Window owner = SwingUtilities.getWindowAncestor(view);
            JDialog dialog = new JDialog(owner, title, java.awt.Dialog.ModalityType.APPLICATION_MODAL);
            dialog.setName("vlx-webview-file-dialog");
            dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
            dialog.setContentPane(chooser);
            chooser.addActionListener(event -> {
                if (javax.swing.JFileChooser.APPROVE_SELECTION.equals(event.getActionCommand())) {
                    if (multiple) {
                        for (java.io.File file : chooser.getSelectedFiles()) chosen.add(file.toPath());
                    } else if (chooser.getSelectedFile() != null) {
                        chosen.add(chooser.getSelectedFile().toPath());
                    }
                }
                dialog.dispose();
            });
            dialog.pack();
            position(dialog);
            dialog.setVisible(true);
        };
        if (SwingUtilities.isEventDispatchThread()) {
            show.run();
        } else {
            try {
                SwingUtilities.invokeAndWait(show);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return java.util.List.of();
            } catch (java.lang.reflect.InvocationTargetException e) {
                return java.util.List.of();
            }
        }
        return java.util.List.copyOf(chosen);
    }

    /** Centers the window on a secondary display if present, otherwise on the primary display. */
    private static void position(Window window) {
        GraphicsEnvironment environment = GraphicsEnvironment.getLocalGraphicsEnvironment();
        GraphicsDevice primary = environment.getDefaultScreenDevice();
        GraphicsDevice target = primary;
        for (GraphicsDevice device : environment.getScreenDevices()) {
            if (device != primary) {
                target = device;
                break;
            }
        }
        Rectangle bounds = target.getDefaultConfiguration().getBounds();
        window.setLocation(bounds.x + (bounds.width - window.getWidth()) / 2,
                bounds.y + (bounds.height - window.getHeight()) / 2);
    }

    private Dialogs() {
    }
}
