package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.MouseButton;
import io.vlinx.webview.browser.callback.OpenFileCallback;
import io.vlinx.webview.browser.callback.OpenFilesCallback;
import io.vlinx.webview.browser.callback.SaveFileCallback;
import io.vlinx.webview.browser.callback.StartDownloadCallback;
import io.vlinx.webview.swing.BrowserView;
import io.vlinx.webview.swing.callback.DefaultOpenFileCallback;
import io.vlinx.webview.swing.callback.DefaultOpenFilesCallback;
import io.vlinx.webview.swing.callback.DefaultSaveFileCallback;
import io.vlinx.webview.swing.callback.DefaultStartDownloadCallback;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.Window;
import java.io.File;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import javax.swing.filechooser.FileNameExtensionFilter;

/** The Swing Default*Callback file choosers and download chooser, driven through a real window on the secondary display. */
public final class SwingDefaultFilesAcceptance {
    private static int checks;
    private static Browser browser;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static boolean waitFor(java.util.function.BooleanSupplier condition, int millis) throws InterruptedException {
        for (int i = 0; i < millis / 50; i++) {
            if (condition.getAsBoolean()) return true;
            Thread.sleep(50);
        }
        return condition.getAsBoolean();
    }

    private static String js(String script) {
        Object value = browser.mainFrame().orElseThrow().executeJavaScript(script);
        return String.valueOf(value);
    }

    private static String result(String id) throws InterruptedException {
        waitFor(() -> !js("String(window.r['" + id + "'] || '')").isEmpty(), 5000);
        return js("String(window.r['" + id + "'] || '')");
    }

    /** Each control is a 400x40 strip; row n is centred at y = 20 + 40 n. */
    private static void click(int row) throws Exception {
        int y = 20 + 40 * row;
        browser.focus();
        browser.sendMouseMove(100, y, 0).get(5, TimeUnit.SECONDS);
        browser.sendMousePress(100, y, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
        browser.sendMouseRelease(100, y, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
    }

    private static JFileChooser chooser() throws InterruptedException {
        waitFor(() -> openDialog() != null, 8000);
        JDialog d = openDialog();
        return d == null ? null : (JFileChooser) d.getContentPane();
    }

    private static JDialog openDialog() {
        for (Window window : Window.getWindows()) {
            if (window instanceof JDialog d && d.isShowing() && "vlx-webview-file-dialog".equals(d.getName())) return d;
        }
        return null;
    }

    private static void approve(JFileChooser chooser, File... files) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            if (chooser.isMultiSelectionEnabled()) chooser.setSelectedFiles(files);
            else chooser.setSelectedFile(files[0]);
            chooser.approveSelection();
        });
    }

    private static void cancel(JFileChooser chooser) throws Exception {
        SwingUtilities.invokeAndWait(chooser::cancelSelection);
    }

    public static void main(String[] args) throws Exception {
        Path work = Files.createDirectories(Path.of(System.getProperty("user.home"), "Temp", "vlxb-swingfiles"));
        Path a = Files.writeString(work.resolve("a.png"), "a");
        Path b = Files.writeString(work.resolve("b.pdf"), "bb");
        Path saved = work.resolve("saved.txt");
        Path downloaded = work.resolve("downloaded.bin");
        Files.deleteIfExists(saved);
        Files.deleteIfExists(downloaded);

        String page = "<!doctype html><style>body{margin:0} input,button,a{display:block;width:400px;height:40px;margin:0;padding:0;border:0}</style>"
                + "<input id=one type=file accept=\"image/*,.pdf\">"
                + "<input id=many type=file multiple>"
                + "<button id=save>save</button>"
                + "<a id=dl href='/file.bin' download>download</a>"
                + "<script>window.r={};"
                + "for (const id of ['one','many']) { const e=document.getElementById(id);"
                + " e.addEventListener('change', () => { r[id] = Array.from(e.files).map(f => f.name).join('|'); });"
                + " e.addEventListener('cancel', () => { r[id] = 'cancel'; }); }"
                + "document.getElementById('save').addEventListener('click', async () => { try {"
                + " const h = await showSaveFilePicker({suggestedName: 'report.txt'});"
                + " const w = await h.createWritable(); await w.write('written by page'); await w.close(); r.save = 'saved:' + h.name;"
                + " } catch (e) { r.save = 'error:' + e.name; } });</script>";
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            boolean file = exchange.getRequestURI().getPath().equals("/file.bin");
            byte[] bytes = (file ? "download body" : page).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", file ? "application/octet-stream" : "text/html; charset=utf-8");
            if (file) exchange.getResponseHeaders().add("Content-Disposition", "attachment; filename=report-data.bin");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(400, 300).build());
        BrowserView[] holder = new BrowserView[1];
        JFrame[] frame = new JFrame[1];
        SwingUtilities.invokeAndWait(() -> {
            holder[0] = BrowserView.newInstance(browser);
            frame[0] = new JFrame("SwingDefaultFilesAcceptance");
            frame[0].add(holder[0]);
            frame[0].setSize(440, 380);
            GraphicsEnvironment env = GraphicsEnvironment.getLocalGraphicsEnvironment();
            GraphicsDevice target = env.getDefaultScreenDevice();
            for (GraphicsDevice device : env.getScreenDevices()) if (device != env.getDefaultScreenDevice()) { target = device; break; }
            Rectangle bounds = target.getDefaultConfiguration().getBounds();
            frame[0].setLocation(bounds.x + (bounds.width - 440) / 2, bounds.y + (bounds.height - 380) / 2);
            frame[0].setVisible(true);
        });
        BrowserView view = holder[0];
        try {
            browser.set(OpenFileCallback.class, new DefaultOpenFileCallback(view));
            browser.set(OpenFilesCallback.class, new DefaultOpenFilesCallback(view));
            browser.set(SaveFileCallback.class, new DefaultSaveFileCallback(view));
            browser.set(StartDownloadCallback.class, new DefaultStartDownloadCallback(view));
            browser.navigation().loadUrlAndWait(base + "/");

            // open one file
            click(0);
            JFileChooser c = chooser();
            check("open file: a single-selection open chooser appears", c != null && c.getDialogType() == JFileChooser.OPEN_DIALOG
                    && !c.isMultiSelectionEnabled());
            String filter = c.getFileFilter() instanceof FileNameExtensionFilter f ? Arrays.toString(f.getExtensions()) : String.valueOf(c.getFileFilter());
            System.out.println("OBSERVED open filter " + filter + " acceptAll=" + c.isAcceptAllFileFilterUsed());
            check("open file: filtered by the page's accept list", c.getFileFilter() instanceof FileNameExtensionFilter f
                    && Arrays.asList(f.getExtensions()).contains("pdf"));
            approve(c, b.toFile());
            check("open file: the chosen file reaches the page", result("one").equals("b.pdf"));
            js("window.r.one = ''; true");
            click(0);
            cancel(chooser());
            check("open file: Cancel reaches the page as a cancel", result("one").equals("cancel"));

            // open several files
            click(1);
            c = chooser();
            check("open files: a multi-selection chooser appears", c != null && c.isMultiSelectionEnabled());
            approve(c, a.toFile(), b.toFile());
            check("open files: all chosen files reach the page", result("many").equals("a.png|b.pdf"));

            // save file
            click(2);
            c = chooser();
            System.out.println("OBSERVED save preset " + (c == null || c.getSelectedFile() == null ? "-" : c.getSelectedFile().getName()));
            check("save file: a save chooser with the suggested name", c != null && c.getDialogType() == JFileChooser.SAVE_DIALOG
                    && c.getSelectedFile() != null && c.getSelectedFile().getName().equals("report.txt"));
            approve(c, saved.toFile());
            check("save file: the page writes into the chosen file", result("save").equals("saved:saved.txt")
                    && waitFor(() -> { try { return Files.readString(saved).equals("written by page"); } catch (Exception e) { return false; } }, 5000));

            // start download
            click(3);
            c = chooser();
            System.out.println("OBSERVED download preset " + (c == null || c.getSelectedFile() == null ? "-" : c.getSelectedFile()));
            check("download: a save chooser in the Downloads folder with the suggested name", c != null && c.getDialogType() == JFileChooser.SAVE_DIALOG
                    && c.getSelectedFile() != null && c.getSelectedFile().getName().equals("report-data.bin")
                    && c.getCurrentDirectory().toPath().equals(Path.of(System.getProperty("user.home"), "Downloads")));
            approve(c, downloaded.toFile());
            check("download: the file lands where chosen", waitFor(() -> {
                try { return Files.exists(downloaded) && Files.readString(downloaded).equals("download body"); } catch (Exception e) { return false; }
            }, 10000));
        } finally {
            SwingUtilities.invokeAndWait(() -> frame[0].dispose());
            browser.close();
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
        System.exit(0);
    }
}
