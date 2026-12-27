package io.vlinx.webview.swing.demo;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.ObjectClosedException;
import io.vlinx.webview.dom.ImageElement;
import io.vlinx.webview.swing.graphics.BitmapImage;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.Base64;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;
import javax.swing.ImageIcon;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;

/** Real DOM image to existing Swing bitmap consumer; does not verify physical screen pixels or cross-frame coordinates. */
public final class DomBitmapConsumerAcceptance {
    private static final int[] COLORS = {0xffff0000, 0xff0000ff, 0x00000000, 0x8000ff00};
    private static final byte[][] BGRA_PRE = {
            {0, 0, (byte) 255, (byte) 255}, {(byte) 255, 0, 0, (byte) 255},
            {0, 0, 0, 0}, {0, (byte) 128, 0, (byte) 128}
    };
    private static int checks;
    private static int failures;
    private static JFrame window;

    private static void check(String name, boolean accepted) {
        checks++;
        if (!accepted) failures++;
        System.out.println((accepted ? "PASS " : "FAIL ") + name);
        if (!accepted) throw new AssertionError(name);
    }

    private static boolean matches(BufferedImage image) {
        if (image.getWidth() != 4 || image.getHeight() != 1) return false;
        for (int x = 0; x < 4; x++) {
            int actual = image.getRGB(x, 0);
            if ((actual >>> 24) != (COLORS[x] >>> 24)) return false;
            for (int shift : new int[]{16, 8, 0}) {
                if (Math.abs(((actual >>> shift) & 255) - ((COLORS[x] >>> shift) & 255)) > 1) return false;
            }
        }
        return true;
    }

    private static boolean closed(ImageElement image) {
        try { image.contents(); return false; }
        catch (ObjectClosedException expected) { return true; }
    }

    public static void main(String[] args) {
        Browser browser = null;
        try {
            Path directory = Files.createDirectory(Path.of("dom-bitmap-page"));
            BufferedImage png = new BufferedImage(4, 1, BufferedImage.TYPE_INT_ARGB);
            for (int x = 0; x < 4; x++) png.setRGB(x, 0, COLORS[x]);
            ByteArrayOutputStream encoded = new ByteArrayOutputStream();
            if (!ImageIO.write(png, "png", encoded)) {
                throw new IllegalStateException("PNG encoder unavailable");
            }
            Path page = directory.resolve("index.html");
            String source = "data:image/png;base64," + Base64.getEncoder().encodeToString(encoded.toByteArray());
            Files.writeString(page, "<!doctype html><meta charset='utf-8'><style>img{width:80px;height:20px}</style>"
                    + "<img id='pixels' src='" + source + "'><img id='spare' src='" + source + "'>");
            AtomicReference<CompletableFuture<Void>> loading = new AtomicReference<>(new CompletableFuture<>());
            browser = Browser.launch(BrowserOptions.builder().url(page.toUri().toString()).size(300, 200)
                    .listener(event -> {
                        if (event instanceof BrowserEvent.LoadFinished) loading.get().complete(null);
                    }).build());
            loading.get().get(20, TimeUnit.SECONDS);
            var document = browser.mainFrame().orElseThrow().document().orElseThrow();
            var image = (ImageElement) document.findElementById("pixels").orElseThrow();
            var spare = (ImageElement) document.findElementById("spare").orElseThrow();
            var bitmap = image.contents();
            byte[] before = bitmap.pixels().clone();
            check("Real image preserves natural dimensions and full pixel length", bitmap.width() == 4 && bitmap.height() == 1
                    && bitmap.pixels().length == 16);
            for (int x = 0; x < 4; x++) {
                check("Real image premultiplied BGRA pixel " + x,
                        Arrays.equals(Arrays.copyOfRange(bitmap.pixels(), x * 4, x * 4 + 4), BGRA_PRE[x]));
            }
            check("CSS dimensions do not alter natural image dimensions", image.boundingClientRectInViewport().width() == 80
                    && image.boundingClientRectInViewport().height() == 20 && bitmap.width() == 4);
            check("Bitmap.toImage preserves red, blue, and alpha", matches(bitmap.toImage()));
            AtomicReference<BufferedImage> converted = new AtomicReference<>();
            SwingUtilities.invokeAndWait(() -> converted.set(BitmapImage.toToolkit(bitmap)));
            check("Swing bitmap consumer matches actual image pixels", matches(converted.get()));
            check("Conversion does not mutate underlying Bitmap bytes", Arrays.equals(before, bitmap.pixels()));
            AtomicReference<Boolean> showing = new AtomicReference<>(false);
            SwingUtilities.invokeAndWait(() -> {
                JLabel label = new JLabel(new ImageIcon(converted.get()));
                window = new JFrame("VlxWebView DOM Image Consumer");
                window.setContentPane(label);
                window.setSize(240, 120);
                var environment = java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment();
                var main = environment.getDefaultScreenDevice();
                var target = main;
                for (var device : environment.getScreenDevices()) {
                    if (device != main) { target = device; break; }
                }
                var bounds = target.getDefaultConfiguration().getBounds();
                window.setLocation(bounds.x + 60, bounds.y + 60);
                window.setVisible(true);
                showing.set(label.isShowing());
            });
            check("Converted image renders in a real Swing display component", showing.get());
            image.close();
            check("Explicit close enforces typed invalidation boundary", closed(image));
            loading.set(new CompletableFuture<>());
            browser.navigate("about:blank").get(10, TimeUnit.SECONDS);
            loading.get().get(20, TimeUnit.SECONDS);
            check("Stale image cannot be read after real document replacement", closed(spare));
        } catch (Throwable error) {
            if (failures == 0) failures++;
            error.printStackTrace(System.err);
        } finally {
            try { SwingUtilities.invokeAndWait(() -> { if (window != null) window.dispose(); }); }
            catch (Throwable error) { failures++; error.printStackTrace(System.err); }
            if (browser != null) browser.close();
        }
        System.out.printf("CHECKS=%d FAILURES=%d%n", checks, failures);
        System.exit(failures == 0 && checks == 12 ? 0 : 1);
    }
}
