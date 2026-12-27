package io.vlinx.webview.integration;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.MouseButton;
import io.vlinx.webview.browser.callback.OpenFolderCallback;
import io.vlinx.webview.swing.BrowserView;
import io.vlinx.webview.swing.callback.DefaultOpenFolderCallback;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.Window;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.SwingUtilities;

/**
 * Swing DefaultOpenFolderCallback end to end, through a real window on the secondary display: a click on a page's
 * folder input (webkitdirectory) shows a directories-only chooser; choosing the folder gives the page every file under
 * it with its relative path and a change event; cancelling gives a cancel event. Needs a CEF with the windowless
 * folder-upload patch. Argument: a scratch directory.
 */
public final class SwingFolderUploadAcceptance {
    private static int checks;
    private static Browser browser;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static boolean waitFor(BooleanSupplier condition, long millis) throws InterruptedException {
        long deadline = System.currentTimeMillis() + millis;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) return true;
            Thread.sleep(100);
        }
        return condition.getAsBoolean();
    }

    private static String js(String code) {
        return String.valueOf((Object) browser.mainFrame().orElseThrow().executeJavaScript(code));
    }

    private static JDialog openDialog() {
        for (Window window : Window.getWindows()) {
            if (window instanceof JDialog d && d.isShowing() && "vlx-webview-file-dialog".equals(d.getName())) return d;
        }
        return null;
    }

    private static JFileChooser clickAndAwaitChooser() throws Exception {
        browser.navigation().loadUrlAndWait("data:text/html,<body style=margin:0><input id=f type=file webkitdirectory"
                + " style='width:300px;height:60px'><script>window.ev=[];f.addEventListener('change',()=>ev.push('change'));"
                + "f.addEventListener('cancel',()=>ev.push('cancel'))</script>");
        browser.focus();
        browser.sendMouseMove(100, 20, 0).get(5, TimeUnit.SECONDS);
        browser.sendMousePress(100, 20, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
        browser.sendMouseRelease(100, 20, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
        waitFor(() -> openDialog() != null, 8000);
        JDialog dialog = openDialog();
        return dialog == null ? null : (JFileChooser) dialog.getContentPane();
    }

    public static void main(String[] args) throws Exception {
        Path root = Path.of(args.length > 0 ? args[0] : System.getProperty("user.home") + "/Temp/vlxb-swing-folder");
        Path folder = root.resolve("pick");
        Files.createDirectories(folder.resolve("sub"));
        Files.writeString(folder.resolve("a.txt"), "one");
        Files.writeString(folder.resolve("sub/b.txt"), "two!");
        browser = Browser.launch(BrowserOptions.builder().hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(340, 200).build());
        JFrame[] frame = new JFrame[1];
        BrowserView[] holder = new BrowserView[1];
        SwingUtilities.invokeAndWait(() -> {
            holder[0] = BrowserView.newInstance(browser);
            frame[0] = new JFrame("SwingFolderUploadAcceptance");
            frame[0].add(holder[0]);
            frame[0].setSize(380, 260);
            GraphicsEnvironment env = GraphicsEnvironment.getLocalGraphicsEnvironment();
            GraphicsDevice target = env.getDefaultScreenDevice();
            for (GraphicsDevice device : env.getScreenDevices()) if (device != env.getDefaultScreenDevice()) { target = device; break; }
            Rectangle bounds = target.getDefaultConfiguration().getBounds();
            frame[0].setLocation(bounds.x + (bounds.width - 380) / 2, bounds.y + (bounds.height - 260) / 2);
            frame[0].setVisible(true);
        });
        try {
            browser.set(OpenFolderCallback.class, new DefaultOpenFolderCallback(holder[0]));
            JFileChooser chooser = clickAndAwaitChooser();
            check("a directories-only chooser appears", chooser != null
                    && chooser.getFileSelectionMode() == JFileChooser.DIRECTORIES_ONLY);
            File picked = folder.toFile();
            SwingUtilities.invokeAndWait(() -> { chooser.setSelectedFile(picked); chooser.approveSelection(); });
            boolean changed = waitFor(() -> js("ev.join(',')").contains("change"), 10000);
            String files = js("Array.from(f.files).map(x => x.webkitRelativePath + ':' + x.size).sort().join(';')");
            System.out.println("OBSERVED " + js("ev.join(',')") + " files " + files);
            check("choosing the folder: change event, every file with its relative path and size",
                    changed && files.equals("pick/a.txt:3;pick/sub/b.txt:4"));

            JFileChooser again = clickAndAwaitChooser();
            SwingUtilities.invokeAndWait(again::cancelSelection);
            check("cancelling the chooser: cancel event and no files",
                    waitFor(() -> js("ev.join(',')").equals("cancel"), 10000) && js("String(f.files.length)").equals("0"));
        } finally {
            SwingUtilities.invokeAndWait(() -> frame[0].dispose());
            browser.close();
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
        System.exit(0);
    }
}
