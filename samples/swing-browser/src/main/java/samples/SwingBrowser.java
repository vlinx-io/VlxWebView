package samples;

import io.vlinx.webview.Browser;
import io.vlinx.webview.Engine;
import io.vlinx.webview.EngineOptions;
import io.vlinx.webview.RenderingMode;
import io.vlinx.webview.browser.event.TitleChanged;
import io.vlinx.webview.swing.BrowserView;
import java.awt.BorderLayout;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;

/**
 * Minimal VlxWebView application: a Swing window with an address bar.
 *
 * <ol>
 *   <li>Create an engine: {@link Engine#newInstance}. On first run, the platform browser host is extracted from the
 *       dependency jar into the system temporary directory and reused afterwards.</li>
 *   <li>Create a browser: {@link Engine#newBrowser()}.</li>
 *   <li>Embed into a window: {@link BrowserView#newInstance(Browser)}, created on the Event Dispatch Thread.</li>
 *   <li>Close the engine when the window closes, which terminates all browsers and host processes it created.</li>
 * </ol>
 *
 * <p>Additionally installs {@link NativeDialogs} to use native OS file dialogs; the "Dialog Test" toolbar button
 * opens a test page covering file pickers, downloads, and JavaScript dialogs.
 */
public final class SwingBrowser {

    public static void main(String[] args) {
        String startUrl = args.length > 0 ? args[0] : "https://www.example.com/";

        Path dataDir = Path.of(System.getProperty("user.home"), ".swing-browser-sample");
        // Engine: off-screen rendering is the sole rendering mode supported by vlx-webview.
        // Setting userDataDir persists cookies, localStorage, etc.; omitting it uses a temp dir removed on close.
        Engine engine = Engine.newInstance(EngineOptions.newBuilder(RenderingMode.OFF_SCREEN)
                .userDataDir(dataDir.resolve("profile"))
                .build());
        Browser browser = engine.newBrowser();

        SwingUtilities.invokeLater(() -> {
            JFrame frame = new JFrame("vlx-webview Sample");
            JTextField address = new JTextField(startUrl);
            JButton go = new JButton("Open");
            JButton title = new JButton("Read Title");
            JButton dialogs = new JButton("Dialog Test");

            // View: includes default Swing handlers for downloads, file pickers, JS dialogs, and context menus
            BrowserView view = BrowserView.newInstance(browser);
            // Switch file dialogs to native OS dialogs; registered callbacks take precedence over defaults
            NativeDialogs.install(browser, frame);

            go.addActionListener(e -> browser.navigation().loadUrl(address.getText().trim()));
            dialogs.addActionListener(e -> browser.navigation().loadUrl(testPage(dataDir).toUri().toString()));
            address.addActionListener(e -> browser.navigation().loadUrl(address.getText().trim()));
            // Call page JavaScript from Java: execute on the main frame using the async callback overload to avoid blocking the EDT
            title.addActionListener(e -> browser.mainFrame().ifPresent(mainFrame ->
                    mainFrame.<String>executeJavaScript("document.title", pageTitle ->
                            SwingUtilities.invokeLater(() -> JOptionPane.showMessageDialog(frame, "Page title: " + pageTitle)))));
            // Browser events: update the window title when the page title changes. Callbacks run off the EDT.
            browser.on(TitleChanged.class, event ->
                    SwingUtilities.invokeLater(() -> frame.setTitle(event.title() + " - vlx-webview Sample")));

            JPanel toolbar = new JPanel(new BorderLayout(4, 0));
            toolbar.add(address, BorderLayout.CENTER);
            JPanel buttons = new JPanel();
            buttons.add(go);
            buttons.add(title);
            buttons.add(dialogs);
            toolbar.add(buttons, BorderLayout.EAST);

            frame.add(toolbar, BorderLayout.NORTH);
            frame.add(view, BorderLayout.CENTER);
            frame.setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
            frame.addWindowListener(new WindowAdapter() {
                @Override
                public void windowClosed(WindowEvent e) {
                    view.close();
                    // Closing the engine blocks briefly, so run it off the Event Dispatch Thread
                    new Thread(() -> {
                        engine.close();
                        System.exit(0);
                    }, "close-engine").start();
                }
            });
            frame.setSize(1200, 800);
            placeOnSecondaryScreen(frame);
            frame.setVisible(true);

            browser.navigation().loadUrl(startUrl);
        });
    }

    /** Copies the bundled test page to a local file so downloads have a valid origin. */
    private static Path testPage(Path dataDir) {
        try (InputStream in = SwingBrowser.class.getResourceAsStream("dialogs.html")) {
            Path page = Files.createDirectories(dataDir).resolve("dialogs.html");
            Files.copy(in, page, StandardCopyOption.REPLACE_EXISTING);
            return page;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Centers on a secondary display if available, otherwise centers on the primary display. */
    private static void placeOnSecondaryScreen(JFrame frame) {
        GraphicsEnvironment env = GraphicsEnvironment.getLocalGraphicsEnvironment();
        GraphicsDevice main = env.getDefaultScreenDevice();
        GraphicsDevice target = main;
        for (GraphicsDevice device : env.getScreenDevices()) {
            if (device != main) {
                target = device;
                break;
            }
        }
        Rectangle bounds = target.getDefaultConfiguration().getBounds();
        frame.setLocation(bounds.x + (bounds.width - frame.getWidth()) / 2,
                bounds.y + (bounds.height - frame.getHeight()) / 2);
    }
}
