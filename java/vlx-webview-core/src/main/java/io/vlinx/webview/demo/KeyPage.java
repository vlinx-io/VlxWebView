package io.vlinx.webview.demo;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Shared HTML test fixture for keyboard and IME acceptance checks: a single-line input,
 * a multi-line textarea, and two buttons.
 *
 * <p>The page records key events in {@code window.log}, button activation counts in
 * {@code window.clicks} (used to verify Enter-key button activation), and IME composition
 * lifecycle events in {@code window.composition}.
 */
public final class KeyPage {

    private KeyPage() {
    }

    public static Path write(Path directory) throws IOException {
        Files.createDirectories(directory);
        Path page = directory.resolve("keys.html");
        Files.writeString(page, HTML, StandardCharsets.UTF_8);
        return page;
    }

    private static final String HTML = """
            <!doctype html>
            <html lang="en">
            <head>
            <meta charset="utf-8">
            <title>Keyboard Test Page</title>
            <style>
              body { font: 16px -apple-system, sans-serif; padding: 24px; background: #fff; }
              input, textarea { font: 16px monospace; width: 520px; padding: 8px;
                                border: 1px solid #888; }
              textarea { height: 120px; }
              button { font: 15px sans-serif; padding: 6px 16px; margin-right: 8px; }
              .row { margin-bottom: 16px; }
              #status { color: #06c; font: 14px monospace; white-space: pre-wrap; }
            </style>
            </head>
            <body>
            <div class="row"><input id="one" placeholder="Single-line input"></div>
            <div class="row"><textarea id="many" placeholder="Multi-line textarea"></textarea></div>
            <div class="row">
              <button id="btn1">Button 1</button>
              <button id="btn2">Button 2</button>
            </div>
            <div class="row" id="status">No key pressed yet</div>
            <script>
            window.log = [];
            window.clicks = { btn1: 0, btn2: 0 };
            var status = document.getElementById('status');

            document.addEventListener('keydown', function (e) {
              window.log.push({ type: 'keydown', key: e.key, code: e.code,
                                shift: e.shiftKey, meta: e.metaKey, ctrl: e.ctrlKey });
              status.textContent = 'Last keydown key=' + e.key + ' code=' + (e.code || '(empty)');
            });
            document.addEventListener('keypress', function (e) {
              window.log.push({ type: 'keypress', key: e.key, charCode: e.charCode });
            });
            document.addEventListener('keyup', function (e) {
              window.log.push({ type: 'keyup', key: e.key });
            });
            ['btn1', 'btn2'].forEach(function (id) {
              document.getElementById(id).addEventListener('click', function () {
                window.clicks[id]++;
              });
            });

            // IME composition events: records preedit updates and committed text.
            window.composition = [];
            ['compositionstart', 'compositionupdate', 'compositionend'].forEach(function (name) {
              document.addEventListener(name, function (e) {
                window.composition.push({ type: name, data: e.data });
              });
            });

            // Focus the single-line input immediately so tests can send keystrokes without clicking first.
            document.getElementById('one').focus();
            </script>
            </body>
            </html>
            """;
}
