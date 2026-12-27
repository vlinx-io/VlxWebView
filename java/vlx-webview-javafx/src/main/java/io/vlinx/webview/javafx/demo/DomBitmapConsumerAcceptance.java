package io.vlinx.webview.javafx.demo;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.ObjectClosedException;
import io.vlinx.webview.dom.ImageElement;
import io.vlinx.webview.javafx.graphics.BitmapImage;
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
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.StackPane;
import javafx.stage.Stage;
import java.util.concurrent.Callable;


/** End-to-end DOM image to JavaFX bitmap consumer acceptance test; does not verify physical screen color or cross-frame coordinates. */
public final class DomBitmapConsumerAcceptance {
    private static Stage window;
    private static ImageView imageView;
    private static final int[] COLORS = {0xffff0000, 0xff0000ff, 0x00000000, 0x8000ff00};
    private static final byte[][] BGRA_PRE = {
            {0, 0, (byte) 255, (byte) 255}, {(byte) 255, 0, 0, (byte) 255},
            {0, 0, 0, 0}, {0, (byte) 128, 0, (byte) 128}
    };
    private static int checks;
    private static int failures;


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

    private static boolean toolkitMatches(Image image) {
        if (image.getWidth() != 4 || image.getHeight() != 1) return false;
        for (int x = 0; x < 4; x++) if (image.getPixelReader().getArgb(x, 0) != COLORS[x]) return false;
        return true;
    }
    private static <T> T fx(Callable<T> work) throws Exception {
        CompletableFuture<T> done = new CompletableFuture<>();
        Platform.runLater(() -> { try { done.complete(work.call()); } catch (Throwable error) { done.completeExceptionally(error); } });
        return done.get(10, TimeUnit.SECONDS);
    }

    private static boolean closed(ImageElement image) {
        try { image.contents(); return false; }
        catch (ObjectClosedException expected) { return true; }
    }

    public static void main(String[] args) {
        Browser browser = null;
        try {
            CompletableFuture<Void> started = new CompletableFuture<>();
            Platform.startup(() -> { Platform.setImplicitExit(false); started.complete(null); });
            started.get(10, TimeUnit.SECONDS);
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
            check("Real image preserves natural dimensions and full pixel buffer length", bitmap.width() == 4 && bitmap.height() == 1
                    && bitmap.pixels().length == 16);
            for (int x = 0; x < 4; x++) {
                check("Real image BGRA premultiplied pixel " + x,
                        Arrays.equals(Arrays.copyOfRange(bitmap.pixels(), x * 4, x * 4 + 4), BGRA_PRE[x]));
            }
            check("CSS dimensions do not alter natural image dimensions", image.boundingClientRectInViewport().width() == 80
                    && image.boundingClientRectInViewport().height() == 20 && bitmap.width() == 4);
            check("Bitmap.toImage preserves red, blue, and alpha channels", matches(bitmap.toImage()));
            AtomicReference<Image> converted = new AtomicReference<>();
            fx(() -> { converted.set(BitmapImage.toToolkit(bitmap)); return null; });
            check("JavaFX bitmap consumer matches actual image pixels", fx(() -> toolkitMatches(converted.get())));
            check("Conversion does not mutate underlying Bitmap bytes", Arrays.equals(before, bitmap.pixels()));
            AtomicReference<Boolean> showing = new AtomicReference<>(false);
            fx(() -> {
                imageView = new ImageView(converted.get());
                imageView.setSmooth(false);
                window = new Stage(); window.setTitle("DOM image public JavaFX consumer");
                window.setScene(new Scene(new StackPane(imageView), 240, 120)); window.show();
                showing.set(window.isShowing() && imageView.getScene() == window.getScene());
                return null;
            });
            check("Converted image displays in a live JavaFX ImageView", showing.get());
            image.close();
            check("Explicit close enforces typed invalidation boundary", closed(image) && fx(() -> toolkitMatches(converted.get())));
            loading.set(new CompletableFuture<>());
            browser.navigate("about:blank").get(10, TimeUnit.SECONDS);
            loading.get().get(20, TimeUnit.SECONDS);
            check("Stale image handle cannot be read after document replacement", closed(spare));
        } catch (Throwable error) {
            if (failures == 0) failures++;
            error.printStackTrace(System.err);
        } finally {
            try { fx(() -> { if (imageView != null) imageView.setImage(null); if (window != null) window.close(); return null; }); }
            catch (Throwable error) { failures++; error.printStackTrace(System.err); }
            if (browser != null) browser.close();
            Platform.exit();
        }
        System.out.printf("CHECKS=%d FAILURES=%d%n", checks, failures);
        System.exit(failures == 0 && checks == 12 ? 0 : 1);
    }
}
