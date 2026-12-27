package samples;

import io.vlinx.webview.Browser;
import io.vlinx.webview.Engine;
import io.vlinx.webview.EngineOptions;
import io.vlinx.webview.RenderingMode;
import io.vlinx.webview.browser.event.TitleChanged;
import io.vlinx.webview.swt.BrowserView;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.MessageBox;
import org.eclipse.swt.widgets.Monitor;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Text;

/**
 * SWT sample: a window with an address bar following the same steps as the Swing sample:
 * create the engine, create a browser, embed it in a view, and close the engine when the window closes.
 *
 * <p>SWT uses native OS controls, so the default file dialogs ({@code FileDialog}, {@code DirectoryDialog})
 * are already native. On macOS, launch with {@code -XstartOnFirstThread} (already configured in {@code pom.xml}).
 */
public final class SwtBrowser {

    public static void main(String[] args) {
        String startUrl = args.length > 0 ? args[0] : "https://www.example.com/";
        Path dataDir = Path.of(System.getProperty("user.home"), ".swt-browser-sample");

        // Engine: on first run, extracts the platform browser host from the dependency jar into the system temp dir and reuses it afterwards
        Engine engine = Engine.newInstance(EngineOptions.newBuilder(RenderingMode.OFF_SCREEN)
                .userDataDir(dataDir.resolve("profile"))
                .build());
        Browser browser = engine.newBrowser();

        Display display = new Display();
        Shell shell = new Shell(display);
        shell.setText("vlx-webview SWT Sample");
        shell.setLayout(new GridLayout(1, false));

        Composite toolbar = new Composite(shell, SWT.NONE);
        toolbar.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        toolbar.setLayout(new GridLayout(4, false));
        Text address = new Text(toolbar, SWT.BORDER | SWT.SINGLE);
        address.setText(startUrl);
        address.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        Button go = button(toolbar, "Open");
        Button title = button(toolbar, "Read Title");
        Button dialogs = button(toolbar, "Dialog Test");

        // View: a standard SWT control laid out just like any other widget
        BrowserView view = BrowserView.newInstance(shell, browser);
        view.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));

        go.addListener(SWT.Selection, e -> browser.navigation().loadUrl(address.getText().trim()));
        address.addListener(SWT.DefaultSelection, e -> browser.navigation().loadUrl(address.getText().trim()));
        dialogs.addListener(SWT.Selection, e -> browser.navigation().loadUrl(testPage(dataDir).toUri().toString()));
        // Call page JavaScript from Java: the callback runs off the UI thread, so switch back via asyncExec
        title.addListener(SWT.Selection, e -> browser.mainFrame().ifPresent(frame ->
                frame.<String>executeJavaScript("document.title", pageTitle -> display.asyncExec(() -> {
                    if (shell.isDisposed()) return;
                    MessageBox box = new MessageBox(shell, SWT.ICON_INFORMATION | SWT.OK); // Native OS message dialog
                    box.setText("Read Title");
                    box.setMessage("Page title: " + pageTitle);
                    box.open();
                }))));
        browser.on(TitleChanged.class, event -> display.asyncExec(() -> {
            if (!shell.isDisposed()) shell.setText(event.title() + " - vlx-webview SWT Sample");
        }));

        shell.setSize(1200, 800);
        placeOnSecondaryMonitor(display, shell);
        shell.open();
        browser.navigation().loadUrl(startUrl);

        while (!shell.isDisposed()) {
            if (!display.readAndDispatch()) display.sleep();
        }
        // Window closed: close the engine (shuts down all browsers and host processes), then dispose the Display
        engine.close();
        display.dispose();
    }

    private static Button button(Composite parent, String text) {
        Button button = new Button(parent, SWT.PUSH);
        button.setText(text);
        return button;
    }

    private static Path testPage(Path dataDir) {
        try (InputStream in = SwtBrowser.class.getResourceAsStream("dialogs.html")) {
            Path page = Files.createDirectories(dataDir).resolve("dialogs.html");
            Files.copy(in, page, StandardCopyOption.REPLACE_EXISTING);
            return page;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Centers on a secondary monitor if available, otherwise centers on the primary monitor. */
    private static void placeOnSecondaryMonitor(Display display, Shell shell) {
        Monitor target = display.getPrimaryMonitor();
        for (Monitor monitor : display.getMonitors()) {
            if (!monitor.equals(display.getPrimaryMonitor())) {
                target = monitor;
                break;
            }
        }
        Rectangle area = target.getClientArea();
        Rectangle size = shell.getBounds();
        shell.setLocation(area.x + (area.width - size.width) / 2, area.y + (area.height - size.height) / 2);
    }
}
