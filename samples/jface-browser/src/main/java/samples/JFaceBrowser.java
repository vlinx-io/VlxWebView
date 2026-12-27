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
import org.eclipse.jface.action.Action;
import org.eclipse.jface.action.ToolBarManager;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.window.ApplicationWindow;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Monitor;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Text;

/**
 * JFace sample: builds the window with {@link ApplicationWindow}, toolbar buttons with JFace {@link Action},
 * and alert dialogs with {@link MessageDialog}. The browser integration is identical to the SWT sample:
 * VlxWebView's SWT {@link BrowserView} is a standard SWT control placed directly inside the JFace window.
 *
 * <p>File dialogs use SWT's native OS dialogs. On macOS, launch with {@code -XstartOnFirstThread}
 * (already configured in {@code pom.xml}).
 */
public final class JFaceBrowser extends ApplicationWindow {

    private final Engine engine;
    private final Browser browser;
    private final Path dataDir;
    private final String startUrl;

    private JFaceBrowser(Engine engine, Path dataDir, String startUrl) {
        super(null);
        this.engine = engine;
        this.browser = engine.newBrowser();
        this.dataDir = dataDir;
        this.startUrl = startUrl;
    }

    public static void main(String[] args) {
        String startUrl = args.length > 0 ? args[0] : "https://www.example.com/";
        Path dataDir = Path.of(System.getProperty("user.home"), ".jface-browser-sample");

        // Engine: on first run, extracts the platform browser host from the dependency jar into the system temp dir and reuses it afterwards
        Engine engine = Engine.newInstance(EngineOptions.newBuilder(RenderingMode.OFF_SCREEN)
                .userDataDir(dataDir.resolve("profile"))
                .build());
        Display display = Display.getDefault();
        JFaceBrowser window = new JFaceBrowser(engine, dataDir, startUrl);
        window.setBlockOnOpen(true);
        window.open(); // Blocks until the window is closed
        // Window closed: close the engine (shuts down all browsers and host processes), then dispose the Display
        engine.close();
        display.dispose();
    }

    @Override
    protected void configureShell(Shell shell) {
        super.configureShell(shell);
        shell.setText("vlx-webview JFace Sample");
    }

    @Override
    protected Point getInitialSize() {
        return new Point(1200, 800);
    }

    @Override
    protected Control createContents(Composite parent) {
        Composite area = new Composite(parent, SWT.NONE);
        area.setLayout(new GridLayout(2, false));

        Text address = new Text(area, SWT.BORDER | SWT.SINGLE);
        address.setText(startUrl);
        address.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        address.addListener(SWT.DefaultSelection, e -> browser.navigation().loadUrl(address.getText().trim()));

        // Toolbar: JFace Actions added to ToolBarManager
        ToolBarManager toolbar = new ToolBarManager(SWT.FLAT | SWT.RIGHT);
        toolbar.add(action("Open", () -> browser.navigation().loadUrl(address.getText().trim())));
        toolbar.add(action("Read Title", this::showTitle));
        toolbar.add(action("Dialog Test", () -> browser.navigation().loadUrl(testPage().toUri().toString())));
        toolbar.createControl(area);

        // View: VlxWebView SWT control filling the second row
        BrowserView view = BrowserView.newInstance(area, browser);
        view.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true, 2, 1));

        browser.on(TitleChanged.class, event -> Display.getDefault().asyncExec(() -> {
            Shell shell = getShell();
            if (shell != null && !shell.isDisposed()) shell.setText(event.title() + " - vlx-webview JFace Sample");
        }));
        browser.navigation().loadUrl(startUrl);
        return area;
    }

    @Override
    protected Point getInitialLocation(Point size) {
        // Center on a secondary monitor if available, otherwise center on the primary monitor
        Display display = Display.getDefault();
        Monitor target = display.getPrimaryMonitor();
        for (Monitor monitor : display.getMonitors()) {
            if (!monitor.equals(display.getPrimaryMonitor())) {
                target = monitor;
                break;
            }
        }
        Rectangle area = target.getClientArea();
        return new Point(area.x + (area.width - size.x) / 2, area.y + (area.height - size.y) / 2);
    }

    /** Calls page JavaScript from Java; the callback runs off the UI thread, so switch back via asyncExec. */
    private void showTitle() {
        browser.mainFrame().ifPresent(frame -> frame.<String>executeJavaScript("document.title",
                pageTitle -> Display.getDefault().asyncExec(() ->
                        MessageDialog.openInformation(getShell(), "Read Title", "Page title: " + pageTitle))));
    }

    private Path testPage() {
        try (InputStream in = JFaceBrowser.class.getResourceAsStream("dialogs.html")) {
            Path page = Files.createDirectories(dataDir).resolve("dialogs.html");
            Files.copy(in, page, StandardCopyOption.REPLACE_EXISTING);
            return page;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Action action(String text, Runnable run) {
        return new Action(text) {
            @Override
            public void run() {
                run.run();
            }
        };
    }
}
