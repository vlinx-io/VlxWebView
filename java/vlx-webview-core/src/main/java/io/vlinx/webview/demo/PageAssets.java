package io.vlinx.webview.demo;

import io.vlinx.webview.scheme.SchemeHandler;
import io.vlinx.webview.scheme.SchemeResponse;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

/**
 * In-memory HTML pages, script, and image assets served over a custom scheme for page-level
 * acceptance checks ({@code PageAcceptance}).
 *
 * <p>Serving the entire test fixture through a custom {@link SchemeHandler} rather than temporary
 * files verifies custom scheme registration on initial load and ensures subresources (scripts and
 * images) also resolve through the same custom scheme.
 */
public final class PageAssets {

    /** Custom scheme name; the main test page URL is {@code app://main/index.html}. */
    public static final String SCHEME = "app";
    public static final String INDEX_URL = "app://main/index.html";
    public static final String SECOND_URL = "app://main/second.html";

    private PageAssets() {
    }

    public static SchemeHandler handler() {
        return request -> switch (request.path()) {
            case "/index.html" -> SchemeResponse.html(indexHtml());
            case "/second.html" -> SchemeResponse.html(secondHtml());
            case "/probe.js" -> SchemeResponse.of(200, "application/javascript",
                    probeJs().getBytes(StandardCharsets.UTF_8));
            case "/dot.png" -> SchemeResponse.of(200, "image/png", dotPng());
            default -> null;   // Returning null produces an HTTP 404 response
        };
    }

    /**
     * Main test page. Element IDs and layout coordinates are referenced directly by the acceptance
     * suite.
     *
     * <p>The page height intentionally exceeds the viewport to exercise popup overlay composition
     * while the underlying page repaints.
     */
    private static String indexHtml() {
        return """
                <!doctype html>
                <html lang="en">
                <head>
                  <meta charset="utf-8">
                  <title>VlxWebView Page Acceptance</title>
                  <style>
                    body { font: 16px -apple-system, sans-serif; margin: 0; padding: 16px;
                           background: #ffffff; }
                    #banner { height: 40px; background: #dddddd; }
                    .row { margin: 12px 0; }
                    #picker { font-size: 16px; }
                    /* Explicit fixed height on the date input: on Linux the placeholder and
                       selected date use different fallback fonts/line-heights, which would shift
                       subsequent elements by a few pixels and skew popup-dismissal pixel diffs. */
                    #day { height: 26px; box-sizing: border-box; }
                    #tall { height: 1400px; background: linear-gradient(#fafafa, #eeeeee); }
                    #drop { width: 260px; height: 60px; border: 2px dashed #888888;
                            line-height: 60px; text-align: center; }
                  </style>
                </head>
                <body>
                  <div id="banner"></div>
                  <div class="row"><select id="picker">
                    <option value="one">Option 1</option>
                    <option value="two">Option 2</option>
                    <option value="three">Option 3</option>
                    <option value="four">Option 4</option>
                  </select></div>
                  <div class="row"><input id="day" type="date"></div>
                  <div class="row"><a id="link" href="app://main/second.html">This is a link</a></div>
                  <div class="row"><a id="blank" href="app://main/second.html" target="_blank">New window link</a></div>
                  <div class="row"><img id="pic" src="dot.png" width="64" height="64" alt="dot"></div>
                  <div class="row"><span id="text">This selectable text content can be selected (\u53ef\u4ee5\u9009\u4e2d)</span></div>
                  <div class="row"><input id="file" type="file" accept=".txt,text/plain"></div>
                  <div class="row"><div id="drop">Drop files here</div></div>
                  <div id="tall"></div>
                  <script src="probe.js"></script>
                  <script>
                    window.__vlxDrop = null;
                    var drop = document.getElementById('drop');
                    window.__vlxDragOver = 0;
                    drop.addEventListener('dragenter', function (e) { e.preventDefault(); });
                    drop.addEventListener('dragover', function (e) {
                      e.preventDefault();
                      window.__vlxDragOver++;
                    });
                    drop.addEventListener('drop', function (e) {
                      e.preventDefault();
                      var names = [];
                      for (var i = 0; i < e.dataTransfer.files.length; i++) {
                        names.push(e.dataTransfer.files[i].name);
                      }
                      window.__vlxDrop = names.join(',');
                    });
                    // Acceptance helpers: measure element bounding box and programmatically select element text.
                    window.__vlxRect = function (id) {
                      var r = document.getElementById(id).getBoundingClientRect();
                      return [r.left, r.top, r.width, r.height].map(Math.round).join(',');
                    };
                    window.__vlxSelect = function (id) {
                      var node = document.getElementById(id);
                      var range = document.createRange();
                      range.selectNodeContents(node);
                      var selection = window.getSelection();
                      selection.removeAllRanges();
                      selection.addRange(range);
                      return selection.toString();
                    };
                  </script>
                </body>
                </html>
                """;
    }

    private static String secondHtml() {
        return """
                <!doctype html>
                <html lang="en">
                <head><meta charset="utf-8"><title>Second Page</title></head>
                <body style="font: 16px sans-serif; padding: 16px">This is the second page.</body>
                </html>
                """;
    }

    /** Subresource script loaded via the custom scheme; sets a flag proving it was fetched and executed. */
    private static String probeJs() {
        return "window.__vlxScriptLoaded = true;\n";
    }

    /** Solid-color 64x64 PNG loaded via the custom scheme; verified via {@code naturalWidth} in the DOM. */
    private static byte[] dotPng() {
        BufferedImage image = new BufferedImage(64, 64, BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        graphics.setColor(new java.awt.Color(0xD2, 0x3B, 0x3B));
        graphics.fillRect(0, 0, 64, 64);
        graphics.dispose();
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            ImageIO.write(image, "png", out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to generate test PNG image", e);
        }
    }
}
