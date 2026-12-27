package io.vlinx.webview.swt.callback;

import io.vlinx.webview.swt.BrowserView;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Monitor;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Text;

/**
 * Shared modal dialog helper for default SWT callbacks: built out of standard SWT widgets (rather
 * than native {@code MessageBox} so automated tests can inspect and click controls), opened on the
 * SWT UI thread under the owning shell and centered on a secondary monitor when available.
 */
final class Dialogs {

    /** Widget data key used by tests to locate default callback dialogs. */
    static final String MARKER = "vlx-webview-default-dialog";

    /**
     * Opens a modal dialog with the given buttons and blocks the caller via a nested SWT event
     * loop until dismissed. Returns the clicked button index, or {@code -1} if the shell was closed.
     *
     * @param text when non-null, adds a text field pre-filled with this value and stores the final
     *             input into {@code typed} on button selection
     */
    static int choose(BrowserView view, String title, String message, String text, AtomicReference<String> typed,
                      List<String> buttons) {
        AtomicInteger chosen = new AtomicInteger(-1);
        Display display = view.getDisplay();
        Runnable show = () -> {
            Shell shell = new Shell(view.getShell(), SWT.DIALOG_TRIM | SWT.APPLICATION_MODAL);
            shell.setText(title);
            shell.setData(MARKER, Boolean.TRUE);
            shell.setLayout(new GridLayout(1, false));
            Label label = new Label(shell, SWT.WRAP);
            label.setText(message);
            label.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
            Text field = null;
            if (text != null) {
                field = new Text(shell, SWT.BORDER | SWT.SINGLE);
                field.setText(text);
                field.setData(MARKER, "text");
                GridData data = new GridData(SWT.FILL, SWT.CENTER, true, false);
                data.widthHint = 280;
                field.setLayoutData(data);
            }
            Composite row = new Composite(shell, SWT.NONE);
            row.setLayout(new GridLayout(buttons.size(), true));
            row.setLayoutData(new GridData(SWT.END, SWT.CENTER, true, false));
            Text input = field;
            for (int i = 0; i < buttons.size(); i++) {
                int index = i;
                Button button = new Button(row, SWT.PUSH);
                button.setText(buttons.get(i));
                button.addListener(SWT.Selection, event -> {
                    chosen.set(index);
                    if (input != null && typed != null) typed.set(input.getText());
                    shell.close();
                });
                if (i == 0) shell.setDefaultButton(button);
            }
            shell.pack();
            position(shell);
            shell.open();
            while (!shell.isDisposed()) {
                if (!display.readAndDispatch()) display.sleep();
            }
        };
        if (display.getThread() == Thread.currentThread()) {
            show.run();
        } else {
            display.syncExec(show);
        }
        return chosen.get();
    }

    /** Centers the dialog on a secondary monitor if available, otherwise on the primary monitor. */
    private static void position(Shell shell) {
        Monitor primary = shell.getDisplay().getPrimaryMonitor();
        Monitor target = primary;
        for (Monitor monitor : shell.getDisplay().getMonitors()) {
            if (!monitor.equals(primary)) {
                target = monitor;
                break;
            }
        }
        Rectangle bounds = target.getClientArea();
        Point size = shell.getSize();
        shell.setLocation(bounds.x + (bounds.width - size.x) / 2, bounds.y + (bounds.height - size.y) / 2);
    }

    private Dialogs() {
    }
}
