package io.vlinx.webview.integration;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.MouseButton;
import io.vlinx.webview.browser.callback.OpenFolderCallback;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

/**
 * Folder upload (&lt;input type=file webkitdirectory&gt;) through OpenFolderCallback: a click on the input asks the
 * callback; open(folder) gives the page every file under the folder with its relative path (folder/a.txt,
 * folder/sub/b.txt) and a change event; cancel() gives a cancel event and no files. Needs a CEF with the windowless
 * folder-upload patch (the engine otherwise waits forever for its upload confirmation). Argument: a scratch directory.
 */
public final class FolderUploadAcceptance {
    private static int checks;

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

    private static String js(Browser browser, String code) {
        return String.valueOf((Object) browser.mainFrame().orElseThrow().executeJavaScript(code));
    }

    private static void clickInput(Browser browser) throws Exception {
        browser.navigation().loadUrlAndWait("data:text/html,<body style=margin:0><input id=f type=file webkitdirectory"
                + " style='width:200px;height:60px'><script>window.ev=[];f.addEventListener('change',()=>ev.push('change'));"
                + "f.addEventListener('cancel',()=>ev.push('cancel'))</script>");
        browser.sendMouseMove(50, 20, 0).get(5, TimeUnit.SECONDS);
        browser.sendMousePress(50, 20, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
        browser.sendMouseRelease(50, 20, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
    }

    public static void main(String[] args) throws Exception {
        Path root = Path.of(args.length > 0 ? args[0] : System.getProperty("user.home") + "/Temp/vlxb-folder-upload");
        Path folder = root.resolve("pick");
        Files.createDirectories(folder.resolve("sub"));
        Files.writeString(folder.resolve("a.txt"), "one");
        Files.writeString(folder.resolve("sub/b.txt"), "two!");
        Browser browser = Browser.launch(BrowserOptions.builder().hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(300, 200).build());
        try {
            AtomicReference<OpenFolderCallback.Params> asked = new AtomicReference<>();
            browser.set(OpenFolderCallback.class, (params, action) -> { asked.set(params); action.open(folder); });
            clickInput(browser);
            check("clicking the folder input asks OpenFolderCallback", waitFor(() -> asked.get() != null, 5000));
            boolean changed = waitFor(() -> js(browser, "ev.join(',')").contains("change"), 10000);
            String files = js(browser, "Array.from(f.files).map(x => x.webkitRelativePath + ':' + x.size).sort().join(';')");
            System.out.println("OBSERVED " + js(browser, "ev.join(',')") + " files " + files);
            check("open(folder): the page gets a change event (no hanging upload confirmation)", changed);
            check("every file under the folder, with its relative path and size", files.equals("pick/a.txt:3;pick/sub/b.txt:4"));

            browser.set(OpenFolderCallback.class, (params, action) -> action.cancel());
            clickInput(browser);
            check("cancel(): the page gets a cancel event and no files",
                    waitFor(() -> js(browser, "ev.join(',')").equals("cancel"), 10000) && js(browser, "String(f.files.length)").equals("0"));
        } finally {
            browser.close();
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
