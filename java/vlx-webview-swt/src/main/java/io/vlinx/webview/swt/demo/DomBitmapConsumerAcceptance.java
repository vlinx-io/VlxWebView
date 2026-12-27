package io.vlinx.webview.swt.demo;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.ObjectClosedException;
import io.vlinx.webview.dom.ImageElement;
import io.vlinx.webview.swt.graphics.BitmapImage;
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
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.graphics.Image;


/** End-to-end acceptance test from real DOM ImageElement contents to SWT BitmapImage consumer. */
public final class DomBitmapConsumerAcceptance {
    private static Display display;
    private static Shell window;
    private static Image convertedImage;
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
        var data = image.getImageData();
        if (data.width != 4 || data.height != 1) return false;
        for (int x = 0; x < 4; x++) {
            var rgb = data.palette.getRGB(data.getPixel(x, 0));
            int actual = data.getAlpha(x, 0) << 24 | rgb.red << 16 | rgb.green << 8 | rgb.blue;
            if (actual != COLORS[x]) return false;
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
            display = new Display();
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
            check("Real DOM image preserves natural dimensions and byte length", bitmap.width() == 4 && bitmap.height() == 1
                    && bitmap.pixels().length == 16);
            for (int x = 0; x < 4; x++) {
                check("Real DOM image premultiplied BGRA pixel " + x,
                        Arrays.equals(Arrays.copyOfRange(bitmap.pixels(), x * 4, x * 4 + 4), BGRA_PRE[x]));
            }
            check("CSS sizing does not alter natural image dimensions", image.boundingClientRectInViewport().width() == 80
                    && image.boundingClientRectInViewport().height() == 20 && bitmap.width() == 4);
            check("Bitmap.toImage preserves red/blue channels and alpha", matches(bitmap.toImage()));
            AtomicReference<Image> converted = new AtomicReference<>();
            convertedImage = BitmapImage.toToolkit(display, bitmap);
            converted.set(convertedImage);
            check("SWT BitmapImage matches expected pixel values", toolkitMatches(converted.get()));
            check("Conversion does not mutate source Bitmap bytes", Arrays.equals(before, bitmap.pixels()));
            AtomicReference<Boolean> showing = new AtomicReference<>(false);
            window = new Shell(display); window.setText("DOM image public SWT consumer");
            Label label = new Label(window, SWT.NONE); label.setImage(convertedImage);
            label.setBounds(10, 10, 100, 40); window.setSize(240, 120); window.open();
            while (display.readAndDispatch()) { }
            showing.set(window.isVisible() && label.isVisible() && label.getImage() == convertedImage);
            check("Converted Image attaches to real SWT Label widget", showing.get());
            image.close();
            check("Explicit close invalidates DOM handle while preserving converted Image", closed(image) && toolkitMatches(converted.get()));
            loading.set(new CompletableFuture<>());
            browser.navigate("about:blank").get(10, TimeUnit.SECONDS);
            loading.get().get(20, TimeUnit.SECONDS);
            check("Navigation invalidates stale DOM image handles", closed(spare));
        } catch (Throwable error) {
            if (failures == 0) failures++;
            error.printStackTrace(System.err);
        } finally {
            if (window != null && !window.isDisposed()) window.dispose();
            if (convertedImage != null && !convertedImage.isDisposed()) convertedImage.dispose();
            if (browser != null) browser.close();
            if (display != null && !display.isDisposed()) display.dispose();
        }
        System.out.printf("CHECKS=%d FAILURES=%d%n", checks, failures);
        System.exit(failures == 0 && checks == 12 ? 0 : 1);
    }
}
