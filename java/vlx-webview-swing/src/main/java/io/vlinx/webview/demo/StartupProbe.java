package io.vlinx.webview.demo;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.swing.BrowserPanel;

import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import javax.swing.WindowConstants;
import java.awt.GraphicsConfiguration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Startup scale-settlement probe: repeatedly launches and closes browser windows, measuring the
 * latency from initial window display until the frame buffer settles at the display's native
 * HiDPI scale factor.
 *
 * <pre>
 * java -cp target/classes -Dvlxwebview.host=&lt;path-to-vlxhost&gt; \
 *      io.vlinx.webview.demo.StartupProbe [rounds]
 * </pre>
 *
 * <p>Opens real Swing windows placed on a secondary display by default so testing does not
 * interrupt the primary workspace.
 */
public final class StartupProbe {

    public static void main(String[] args) throws Exception {
        int rounds = args.length > 0 ? Integer.parseInt(args[0]) : 10;
        if (rounds <= 0) {
            throw new IllegalArgumentException("Startup probe rounds must be greater than 0");
        }
        var host = BrowserOptions.defaultHostExecutable();
        if (host == null) {
            System.err.println("Host executable not found; specify via -Dvlxwebview.host=<path>");
            System.exit(2);
        }
        DemoScreen.printScreens();
        long slowest = 0;
        int timedOut = 0;

        for (int round = 1; round <= rounds; round++) {
            CompletableFuture<Void> created = new CompletableFuture<>();
            try (Browser browser = Browser.launch(BrowserOptions.builder()
                    .hostExecutable(host)
                    .url("about:blank")
                    .size(900, 640)
                    .listener(event -> {
                        if (event instanceof BrowserEvent.BrowserCreated) {
                            created.complete(null);
                        }
                    })
                    .build()); ProbeWindow window = new ProbeWindow()) {

                long shownAt = System.nanoTime();
                CompletableFuture<BrowserPanel> ready = new CompletableFuture<>();
                SwingUtilities.invokeLater(() -> {
                    try {
                        window.panel = new BrowserPanel(browser);
                        window.frame = new JFrame("Startup Probe");
                        window.frame.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
                        window.frame.setContentPane(window.panel);
                        window.frame.pack();
                        DemoScreen.place(window.frame);
                        window.frame.setVisible(true);
                        window.panel.start();
                        ready.complete(window.panel);
                    } catch (Throwable failure) {
                        ready.completeExceptionally(failure);
                    }
                });
                BrowserPanel panel = ready.get(15, TimeUnit.SECONDS);

                double screenScale = onEdt(panel);
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
                long settledAt = -1;
                while (System.nanoTime() < deadline) {
                    if (Math.abs(browser.frameBuffer().scaleFactor() - screenScale) < 0.001) {
                        settledAt = System.nanoTime();
                        break;
                    }
                    Thread.sleep(20);
                }

                long millis = settledAt < 0 ? -1 : (settledAt - shownAt) / 1_000_000;
                if (millis < 0) {
                    timedOut++;
                } else {
                    slowest = Math.max(slowest, millis);
                }
                System.out.printf("Round %2d: screen %.1fx, %s, negotiations=%d, failures=%d%n", round,
                        screenScale, millis < 0 ? "did not settle within 15 s" : "settled in " + millis + " ms",
                        panel.resizeNegotiations(), panel.negotiationFailures());
            }
        }

        System.out.printf("%nSlowest: %d ms, timed out: %d%n", slowest, timedOut);
        System.exit(timedOut == 0 ? 0 : 1);
    }

    private static double onEdt(BrowserPanel panel) throws Exception {
        CompletableFuture<Double> result = new CompletableFuture<>();
        SwingUtilities.invokeLater(() -> {
            try {
                GraphicsConfiguration configuration = panel.getGraphicsConfiguration();
                result.complete(configuration == null ? 1.0
                        : configuration.getDefaultTransform().getScaleX());
            } catch (Throwable failure) {
                result.completeExceptionally(failure);
            }
        });
        return result.get(10, TimeUnit.SECONDS);
    }

    private static final class ProbeWindow implements AutoCloseable {
        private BrowserPanel panel;
        private JFrame frame;

        @Override
        public void close() throws Exception {
            SwingUtilities.invokeAndWait(() -> {
                try {
                    if (panel != null) {
                        panel.close();
                    }
                } finally {
                    if (frame != null) {
                        frame.dispose();
                    }
                }
            });
        }
    }
}
