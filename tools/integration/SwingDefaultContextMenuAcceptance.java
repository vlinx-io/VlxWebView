package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.MouseButton;
import io.vlinx.webview.browser.callback.ShowContextMenuCallback;
import io.vlinx.webview.swing.BrowserView;
import io.vlinx.webview.swing.callback.DefaultShowContextMenuCallback;
import java.awt.Component;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.Point;
import java.awt.Rectangle;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JFrame;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.MenuElement;
import javax.swing.MenuSelectionManager;
import javax.swing.SwingUtilities;

/** The Swing DefaultShowContextMenuCallback on real right clicks in a window on the secondary display. No clipboard command is clicked. */
public final class SwingDefaultContextMenuAcceptance {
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

    private static JPopupMenu popup() throws Exception {
        AtomicReference<JPopupMenu> out = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> {
            for (MenuElement element : MenuSelectionManager.defaultManager().getSelectedPath()) {
                if (element instanceof JPopupMenu p && p.isVisible() && "vlx-webview-context-menu".equals(p.getName())) out.set(p);
            }
        });
        return out.get();
    }

    private static JPopupMenu rightClick(int x, int y) throws Exception {
        for (int attempt = 0; attempt < 3; attempt++) {
            browser.focus();
            browser.sendMouseMove(x, y, 0).get(5, TimeUnit.SECONDS);
            browser.sendMousePress(x, y, MouseButton.RIGHT, 1, 0).get(5, TimeUnit.SECONDS);
            browser.sendMouseRelease(x, y, MouseButton.RIGHT, 1, 0).get(5, TimeUnit.SECONDS);
            for (int i = 0; i < 60; i++) {
                JPopupMenu p = popup();
                if (p != null) return p;
                Thread.sleep(50);
            }
        }
        return null;
    }

    private static List<String> items(JPopupMenu p) throws Exception {
        List<String> out = new ArrayList<>();
        SwingUtilities.invokeAndWait(() -> {
            for (Component c : p.getComponents()) if (c instanceof JMenuItem i) out.add(i.getText() + (i.isEnabled() ? "" : "(disabled)"));
        });
        return out;
    }

    private static void click(JPopupMenu p, String text) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            for (Component c : p.getComponents()) {
                if (c instanceof JMenuItem i && text.equals(i.getText())) { i.doClick(); return; }
            }
            throw new IllegalStateException("no item " + text);
        });
    }

    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            byte[] bytes = ("<!doctype html><title>" + path + "</title><body style='margin:0'><p>page " + path
                    + "<textarea id=t style='position:absolute;left:10px;top:150px;width:200px;height:60px'>some text here</textarea>")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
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
            frame[0] = new JFrame("SwingDefaultContextMenuAcceptance");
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
            browser.set(ShowContextMenuCallback.class, new DefaultShowContextMenuCallback(view));
            browser.navigation().loadUrlAndWait(base + "/a");
            browser.navigation().loadUrlAndWait(base + "/b");
            Thread.sleep(300);

            JPopupMenu menu = rightClick(60, 40);
            check("a right click on the page opens the menu", menu != null);
            List<String> pageItems = items(menu);
            System.out.println("OBSERVED page menu " + pageItems);
            check("page menu: Back enabled, Forward disabled, Reload", pageItems.equals(List.of("Back", "Forward(disabled)", "Reload")));
            Point viewOrigin = view.getLocationOnScreen();
            Point menuOrigin = menu.getLocationOnScreen();
            System.out.println("OBSERVED menu at " + menuOrigin + " view at " + viewOrigin);
            check("the menu opens where the click was", Math.abs(menuOrigin.x - viewOrigin.x - 60) <= 2 && Math.abs(menuOrigin.y - viewOrigin.y - 40) <= 2);
            click(menu, "Back");
            check("Back goes back", waitFor(() -> browser.url().endsWith("/a"), 5000));
            check("the menu closes after a choice", popup() == null);

            menu = rightClick(60, 40);
            System.out.println("OBSERVED second menu " + (menu == null ? "none" : items(menu)));
            check("after a choice the next right click opens a menu again", menu != null && items(menu).equals(List.of("Back", "Forward", "Reload")));   // about:blank is still behind /a
            click(menu, "Forward");
            check("Forward goes forward", waitFor(() -> browser.url().endsWith("/b"), 5000));

            menu = rightClick(100, 180);
            List<String> editItems = items(menu);
            System.out.println("OBSERVED editable menu " + editItems);
            check("editable menu: Cut, Copy, Paste, Select All", editItems.equals(List.of("Cut", "Copy", "Paste", "Select All")));
            click(menu, "Select All");
            check("Select All selects the text box content", waitFor(() -> js("(function(){var t=document.getElementById('t');"
                    + "return t.selectionStart + ',' + t.selectionEnd;})()").equals("0,14"), 3000));
        } finally {
            SwingUtilities.invokeAndWait(() -> frame[0].dispose());
            browser.close();
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
        System.exit(0);
    }
}
