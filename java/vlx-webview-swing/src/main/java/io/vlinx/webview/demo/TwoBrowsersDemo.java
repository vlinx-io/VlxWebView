package io.vlinx.webview.demo;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.swing.BrowserPanel;

import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import javax.swing.WindowConstants;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.nio.file.Path;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;

/**
 * Interactive demo launching two isolated browser instances simultaneously, each loading a web page
 * in its own Swing window.
 *
 * <pre>
 * java -cp target/classes -Dvlxwebview.host=&lt;path-to-vlxhost&gt; \
 *      io.vlinx.webview.demo.TwoBrowsersDemo [url1] [url2]
 * </pre>
 *
 * <p>All browser events are logged to standard output, including {@link BrowserEvent.HostTerminated}.
 * To observe process isolation in action, send {@code kill -9} to one of the printed host PIDs and
 * verify that the second browser window continues running unaffected.
 */
public final class TwoBrowsersDemo {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");

    public static void main(String[] args) throws Exception {
        Path host = BrowserOptions.defaultHostExecutable();
        if (host == null) {
            System.err.println("Host executable not found; specify via -Dvlxwebview.host=<path>");
            System.exit(2);
        }
        String firstUrl = args.length > 0 ? args[0] : "https://example.com";
        String secondUrl = args.length > 1 ? args[1] : "https://www.iana.org/help/example-domains";

        Browser first = launch(host, firstUrl);
        Browser second;
        try { second = launch(host, secondUrl); }
        catch (Exception | Error error) {
            try { first.close(); }
            catch (RuntimeException | Error cleanup) { error.addSuppressed(cleanup); }
            throw error;
        }

        BrowserPanel[] panels = new BrowserPanel[2];
        JFrame[] frames = new JFrame[2];
        try {
            SwingUtilities.invokeAndWait(() -> {
                openWindow(first, "Instance 1 - " + firstUrl, 40, 60, panels, frames, 0);
                openWindow(second, "Instance 2 - " + secondUrl, 120, 140, panels, frames, 1);
            });
        } catch (Exception | Error error) {
            try {
                SwingUtilities.invokeAndWait(() -> {
                    for (int i = 0; i < panels.length; i++) {
                        try { if (panels[i] != null) panels[i].close(); }
                        catch (RuntimeException | Error cleanup) { error.addSuppressed(cleanup); }
                        try { if (frames[i] != null) frames[i].dispose(); }
                        catch (RuntimeException | Error cleanup) { error.addSuppressed(cleanup); }
                    }
                });
            } catch (Exception | Error cleanup) {
                error.addSuppressed(cleanup);
            } finally {
                try { first.close(); }
                catch (RuntimeException | Error cleanup) { error.addSuppressed(cleanup); }
                try { second.close(); }
                catch (RuntimeException | Error cleanup) { error.addSuppressed(cleanup); }
            }
            throw error;
        }
    }

    private static Browser launch(Path host, String url) throws Exception {
        Browser browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(host)
                .url(url)
                .size(1024, 700)
                .build());
        System.out.printf("%s Instance %s started, host pid %d, instance dir %s%n",
                LocalTime.now().format(TIME), browser.instanceId(), browser.hostProcessId(),
                browser.instanceDirectory());
        browser.addListener(event -> {
            System.out.printf("%s [%s] %s%n", LocalTime.now().format(TIME), browser.instanceId(), event);
            if (event instanceof BrowserEvent.HostTerminated) {
                System.out.printf("%s [%s] Host terminated; this instance is defunct while the other remains unaffected%n",
                        LocalTime.now().format(TIME), browser.instanceId());
            }
        });
        return browser;
    }

    private static void openWindow(Browser browser, String title, int x, int y,
                                   BrowserPanel[] panels, JFrame[] frames, int index) {
        BrowserPanel panel = new BrowserPanel(browser);
        panels[index] = panel;
        JFrame frame = new JFrame(title);
        frames[index] = frame;
        frame.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        frame.setContentPane(panel);
        frame.pack();
        DemoScreen.place(frame);
        frame.setLocation(frame.getX() + x, frame.getY() + y);
        frame.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                panel.close();
                // Browser.close() waits for the host process to exit; run it off the EDT.
                new Thread(browser::close, "close-" + browser.instanceId()).start();
            }
        });
        frame.setVisible(true);
        panel.start();
    }
}
