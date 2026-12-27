package io.vlinx.webview.demo;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Shared HTML test fixture used across the JavaFX, SWT, and Compose UI toolkit acceptance suites.
 *
 * <p>All three UI toolkits verify the same core visual and input behaviors (pixel rendering,
 * mouse clicks and scrolling, keyboard input, and HiDPI scaling), so sharing a single zero-dependency
 * page generator keeps verification uniform without duplicating markup across toolkit modules.
 *
 * <h2>Page Elements and Their Purpose</h2>
 *
 * <ul>
 *   <li><b>Top-left solid color swatch</b> ({@link #SWATCH_COLOR}, {@link #SWATCH_SIZE}x{@link #SWATCH_SIZE}
 *       CSS pixels): verifies color channel ordering and byte endianness by sampling rendered pixels.</li>
 *   <li><b>Fixed-position navigation link</b> (at {@link #LINK_X}, {@link #LINK_Y}): verifies mouse
 *       click hit-testing and coordinate scaling across DPI changes.</li>
 *   <li><b>Text input field</b> (at {@link #INPUT_X}, {@link #INPUT_Y}): verifies keyboard typing,
 *       storing entered characters in {@code window.__typed}.</li>
 *   <li><b>Dense fine-print text block</b>: provides high-frequency glyph edges for measuring
 *       HiDPI/Retina sharpness via {@link FrameChecks#edgeEnergy}.</li>
 *   <li><b>Tall spacer block</b>: enables vertical scrolling and records {@code window.scrollY}
 *       into {@code window.__scrolled} for mouse-wheel verification.</li>
 * </ul>
 */
public final class UiTestPage {

    /** Top-left swatch RGB color ({@code 0xRRGGBB}) with three distinct channel values to catch channel swaps. */
    public static final int SWATCH_COLOR = 0x2E86C1;

    /** Width and height of the color swatch in CSS pixels. */
    public static final int SWATCH_SIZE = 80;

    /** Center Y coordinate of the navigation link in CSS pixels (paired with {@link #LINK_X}). */
    public static final int LINK_Y = 110;

    /** Center X coordinate of the navigation link in CSS pixels. */
    public static final int LINK_X = 60;

    /** Center coordinates of the text input field in CSS pixels. */
    public static final int INPUT_X = 160;
    public static final int INPUT_Y = 160;

    private UiTestPage() {
    }

    /**
     * Writes both the main test page and its link target page into {@code directory} and returns
     * the path to {@code main.html}.
     *
     * <p>The target page always carries the title {@code Second Page}, which acceptance tests
     * inspect to confirm link navigation succeeded.
     */
    public static Path write(Path directory) throws IOException {
        Files.createDirectories(directory);
        Path second = directory.resolve("second.html");
        Files.writeString(second, secondHtml(), StandardCharsets.UTF_8);
        Path main = directory.resolve("main.html");
        Files.writeString(main, mainHtml(), StandardCharsets.UTF_8);
        return main;
    }

    private static String mainHtml() {
        return """
                <!doctype html>
                <html lang="en">
                <head>
                <meta charset="utf-8">
                <title>Component Test Page</title>
                <style>
                  * { box-sizing: border-box; }
                  body { margin: 0; padding: 0; background: #ffffff;
                         font: 13px -apple-system, "PingFang SC", sans-serif; color: #222; }
                  #swatch { position: absolute; left: 0; top: 0;
                            width: %dpx; height: %dpx; background: #%06X; }
                  #link { position: absolute; left: 20px; top: %dpx;
                          font-size: 15px; color: #1a0dab; }
                  #text { position: absolute; left: 20px; top: %dpx;
                          width: 280px; height: 28px; font: 14px monospace; padding: 4px; }
                  #fine { position: absolute; left: 0; top: 210px; right: 0;
                          font-size: 11px; line-height: 15px; letter-spacing: 0.2px;
                          padding: 0 12px; }
                  #tall { height: 4000px; }
                </style>
                </head>
                <body>
                <div id="swatch"></div>
                <a id="link" href="second.html">Go to Second Page</a>
                <input id="text" type="text">
                <div id="fine">%s</div>
                <div id="tall"></div>
                <script>
                  window.__typed = '';
                  window.__scrolled = 0;
                  document.getElementById('text').addEventListener('input', function (e) {
                    window.__typed = e.target.value;
                  });
                  window.addEventListener('scroll', function () {
                    window.__scrolled = Math.round(window.scrollY);
                  });
                </script>
                </body>
                </html>
                """.formatted(SWATCH_SIZE, SWATCH_SIZE, SWATCH_COLOR, LINK_Y - 8, INPUT_Y - 14,
                fineText());
    }

    /** Generates dense small-print lines with high-stroke-density glyphs for Retina sharpness measurement. */
    private static String fineText() {
        StringBuilder text = new StringBuilder();
        for (int line = 0; line < 40; line++) {
            text.append("<div>Sharpness test ")
                    .append(line)
                    .append(" stroke density iiillmmwwWWMM 0123456789 ")
                    .append("\u8d62\u9efc\u9f49\u7228\u946b\u77d7\u8e9e\u8e40 The quick brown fox jumps over the lazy dog.</div>\n");
        }
        return text.toString();
    }

    private static String secondHtml() {
        return """
                <!doctype html>
                <html lang="en">
                <head><meta charset="utf-8"><title>Second Page</title></head>
                <body style="margin:0;background:#f5a623;font:20px -apple-system,sans-serif">
                <p style="padding:40px">This is the second page, confirming the link was clicked.</p>
                </body>
                </html>
                """;
    }
}
