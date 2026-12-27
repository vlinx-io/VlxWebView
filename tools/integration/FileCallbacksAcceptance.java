package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.MouseButton;
import io.vlinx.webview.browser.callback.OpenFileCallback;
import io.vlinx.webview.browser.callback.OpenFilesCallback;
import io.vlinx.webview.browser.callback.OpenFolderCallback;
import io.vlinx.webview.browser.callback.SaveFileCallback;
import io.vlinx.webview.navigation.Navigation;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** OpenFile/OpenFiles/OpenFolder/SaveFileCallback on real file choosers opened by user clicks. */
public final class FileCallbacksAcceptance {
    private static int checks;
    private static Browser browser;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static Object js(String code) throws Exception {
        return browser.executeJavaScript(code).get(20, TimeUnit.SECONDS);
    }

    private static String waitForJs(String expression) throws Exception {
        // up to 20 s: under a full regression the page's file write can take longer than the old 8 s (regression 90)
        for (int i = 0; i < 400; i++) {
            Object value = js(expression);
            if (value != null && !String.valueOf(value).isEmpty()) return String.valueOf(value);
            Thread.sleep(50);
        }
        return "";
    }

    /** Each control is a 400x40 strip; row n is centred at y = 20 + 40 n. */
    private static void click(int row) throws Exception {
        int y = 20 + 40 * row;
        browser.setFocus(true).get(5, TimeUnit.SECONDS);
        browser.sendMouseMove(100, y, 0).get(5, TimeUnit.SECONDS);
        browser.sendMousePress(100, y, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
        browser.sendMouseRelease(100, y, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
    }

    public static void main(String[] args) throws Exception {
        Path work = Files.createDirectories(Path.of(System.getProperty("user.home"), "Temp", "vlx-webview-file-callbacks"));
        Path a = Files.writeString(work.resolve("a.png"), "a");
        Path b = Files.writeString(work.resolve("b.pdf"), "bb");
        Path folder = Files.createDirectories(work.resolve("folder"));
        Files.writeString(folder.resolve("inside.txt"), "x");
        Path saved = work.resolve("saved.txt");
        Files.deleteIfExists(saved);

        String page = "<!doctype html><style>body{margin:0} input,button{display:block;width:400px;height:40px;margin:0;padding:0;border:0}</style>"
                + "<input id=one type=file accept=\"image/*,.pdf\">"
                + "<input id=many type=file multiple accept=\"image/*\">"
                + "<input id=dir type=file webkitdirectory>"
                + "<button id=save>save</button>"
                + "<input id=plain type=file>"
                + "<script>window.r={};"
                + "for (const id of ['one','many','dir','plain']) { const e=document.getElementById(id);"
                + " e.addEventListener('change', () => { r[id] = Array.from(e.files).map(f => f.webkitRelativePath || f.name).join('|'); });"
                + " e.addEventListener('cancel', () => { r[id] = 'cancel'; }); }"
                + "document.getElementById('save').addEventListener('click', async () => { try {"
                + " const h = await showSaveFilePicker({suggestedName: 'report.txt', types: [{description: 'Text file', accept: {'text/plain': ['.txt']}}]});"
                + " const w = await h.createWritable(); await w.write('written by page'); await w.close(); r.save = 'saved:' + h.name;"
                + " } catch (e) { r.save = 'error:' + e.name; } });</script>";
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] bytes = page.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/";

        browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(400, 300).build());
        Navigation nav = browser.navigation();
        try {
            nav.loadUrlAndWait(url);

            // Advisable contract with one of the file callbacks.
            OpenFileCallback cancelling = (p, tell) -> tell.cancel();
            check("set returns null when nothing was registered", browser.set(OpenFileCallback.class, cancelling) == null);
            AtomicReference<OpenFileCallback.Params> one = new AtomicReference<>();
            List<OpenFileCallback.Action> actions = new CopyOnWriteArrayList<>();
            check("set returns the previous callback", browser.set(OpenFileCallback.class,
                    (p, tell) -> { one.set(p); actions.add(tell); tell.open(a); }) == cancelling);

            click(0);
            check("OpenFileCallback.Action.open -> input gets the file", "a.png".equals(waitForJs("r.one || ''")));
            OpenFileCallback.Params p = one.get();
            System.out.println("OBSERVED open params dir='" + p.suggestedDirectory() + "' ext=" + p.acceptableExtensions()
                    + " desc='" + p.filterDescription() + "' all=" + p.acceptAll());
            check("OpenFileCallback.Params.acceptableExtensions from accept, without dots",
                    p.acceptableExtensions().contains("png") && p.acceptableExtensions().contains("pdf")
                            && p.acceptableExtensions().stream().noneMatch(e -> e.startsWith(".")));
            check("OpenFileCallback.Params.filterDescription from the accept types", "Image Files".equals(p.filterDescription()));
            check("OpenFileCallback.Params.acceptAll", p.acceptAll());
            check("OpenFileCallback.Params.suggestedDirectory is an absolute directory", Path.of(p.suggestedDirectory()).isAbsolute() && Files.isDirectory(Path.of(p.suggestedDirectory())));
            boolean secondAnswerRejected;
            try { actions.get(0).cancel(); secondAnswerRejected = false; } catch (IllegalStateException e) { secondAnswerRejected = true; }
            check("an Action answers only once (isClosed, then IllegalStateException)", actions.get(0).isClosed() && secondAnswerRejected);

            browser.set(OpenFileCallback.class, (q, tell) -> tell.cancel());
            js("r.plain = ''");
            click(4);
            check("OpenFileCallback.Action.cancel -> input cancel event", "cancel".equals(waitForJs("r.plain || ''")));
            AtomicReference<OpenFileCallback.Params> plain = new AtomicReference<>();
            browser.set(OpenFileCallback.class, (q, tell) -> { plain.set(q); throw new IllegalStateException("boom"); });
            js("r.plain = ''");
            click(4);
            check("callback throwing -> cancel", "cancel".equals(waitForJs("r.plain || ''")));
            check("no accept attribute -> empty extensions and description",
                    plain.get().acceptableExtensions().isEmpty() && plain.get().filterDescription().isEmpty());

            browser.set(OpenFileCallback.class, (q, tell) -> new Thread(() -> {
                try { Thread.sleep(500); } catch (InterruptedException ignored) { }
                tell.open(b);
            }).start());
            js("r.plain = ''");
            click(4);
            check("answering later from another thread works", "b.pdf".equals(waitForJs("r.plain || ''")));

            AtomicReference<OpenFilesCallback.Params> many = new AtomicReference<>();
            browser.set(OpenFilesCallback.class, (q, tell) -> { many.set(q); tell.open(a, b); });
            click(1);
            check("OpenFilesCallback.Action.open(paths...) -> input gets all files", "a.png|b.pdf".equals(waitForJs("r.many || ''")));
            System.out.println("OBSERVED open-multiple ext=" + many.get().acceptableExtensions() + " desc='" + many.get().filterDescription() + "'");
            check("OpenFilesCallback.Params.acceptableExtensions expands image/*", many.get().acceptableExtensions().contains("png") && many.get().acceptableExtensions().contains("jpg"));
            check("OpenFilesCallback.Params.filterDescription is Image Files for image/*", "Image Files".equals(many.get().filterDescription()));
            browser.set(OpenFilesCallback.class, (q, tell) -> tell.cancel());
            js("r.many = ''");
            click(1);
            check("OpenFilesCallback.Action.cancel", "cancel".equals(waitForJs("r.many || ''")));

            AtomicReference<SaveFileCallback.Params> save = new AtomicReference<>();
            browser.set(SaveFileCallback.class, (q, tell) -> { save.set(q); tell.save(saved); });
            click(3);
            String saveResult = waitForJs("r.save || ''");
            SaveFileCallback.Params sp = save.get();
            System.out.println("OBSERVED save " + saveResult + (sp == null ? " (callback not called)" : " name='" + sp.suggestedFileName()
                    + "' dir='" + sp.suggestedDirectory() + "' ext=" + sp.acceptableExtensions() + " desc='" + sp.filterDescription()
                    + "' all=" + sp.acceptAll()));
            check("SaveFileCallback.Action.save -> page writes to the chosen path", "saved:saved.txt".equals(saveResult)
                    && Files.readString(saved).equals("written by page"));
            check("SaveFileCallback.Params.suggestedFileName", "report.txt".equals(sp.suggestedFileName()));
            check("SaveFileCallback.Params.suggestedDirectory is the directory of the default path", !sp.suggestedDirectory().isEmpty()
                    && Path.of(sp.suggestedDirectory()).isAbsolute());
            // The engine passes no filters for showSaveFilePicker types; extensions/description are not verified here.
            System.out.println("OBSERVED save filters ext=" + sp.acceptableExtensions() + " desc='" + sp.filterDescription() + "'");
            check("SaveFileCallback.Params.acceptAll", sp.acceptAll());
            browser.set(SaveFileCallback.class, (q, tell) -> tell.cancel());
            js("r.save = ''");
            click(3);
            check("SaveFileCallback.Action.cancel -> AbortError", "error:AbortError".equals(waitForJs("r.save || ''")));

            // Folder: cancel first (an accepted folder upload never completes in this engine, see below).
            AtomicReference<OpenFolderCallback.Params> dir = new AtomicReference<>();
            browser.set(OpenFolderCallback.class, (q, tell) -> { dir.set(q); tell.cancel(); });
            js("r.dir = ''");
            click(2);
            check("OpenFolderCallback.Action.cancel -> input cancel event", "cancel".equals(waitForJs("r.dir || ''")));
            System.out.println("OBSERVED folder dir='" + dir.get().suggestedDirectory() + "'");
            check("OpenFolderCallback.Params.suggestedDirectory is the last used directory", dir.get().suggestedDirectory().equals(work.toString()));

            // Explicit handler wins; remove restores the manual path.
            AtomicReference<Boolean> callbackCalled = new AtomicReference<>(false);
            browser.set(OpenFileCallback.class, (q, tell) -> { callbackCalled.set(true); tell.open(a); });
            browser.setAsyncFileDialogHandler(request -> CompletableFuture.completedFuture(List.of(b))).get(5, TimeUnit.SECONDS);
            js("r.plain = ''");
            click(4);
            check("explicit handler takes precedence", "b.pdf".equals(waitForJs("r.plain || ''")) && !callbackCalled.get());
            browser.setAsyncFileDialogHandler(null).get(5, TimeUnit.SECONDS);
            check("remove returns the removed callback", browser.remove(OpenFileCallback.class) != null
                    && browser.get(OpenFileCallback.class).isEmpty());
            // Accepting a folder needs the patched CEF; FolderUploadAcceptance covers it.
        } finally {
            try { Files.copy(browser.instanceDirectory().resolve("host.log"), work.resolve("host.log"),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING); } catch (Exception ignored) { }
            browser.close();
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
