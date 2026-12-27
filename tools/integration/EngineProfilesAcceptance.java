package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.Engine;
import io.vlinx.webview.EngineOptions;
import io.vlinx.webview.RenderingMode;
import io.vlinx.webview.profile.Profile;
import io.vlinx.webview.profile.Profiles;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Engine.profiles(): profiles inside one engine process. Browsers of one profile share cookies and local storage at the
 * same time; profiles do not see each other; an incognito profile writes nothing to disk; named profiles and the default
 * one survive an engine restart on the same user data directory; delete rules as in 9.5.0 for the default profile.
 * Argument: a scratch directory (used as the engine's user data directory).
 */
public final class EngineProfilesAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static boolean throwsType(Class<? extends Throwable> type, Runnable action) {
        try { action.run(); return false; } catch (RuntimeException e) { return type.isInstance(e); }
    }

    private static String js(Browser browser, String script) {
        Object value = browser.mainFrame().orElseThrow().executeJavaScript(script);
        return String.valueOf(value);
    }

    /** Load the page and return what it sees: its local storage value and whether the persistent cookie is there. */
    private static String seen(Browser browser, String page) {
        browser.navigation().loadUrlAndWait(page);
        return js(browser, "String(localStorage.getItem('k')) + '|' + (document.cookie.indexOf('c=') >= 0 ? document.cookie : 'none')");
    }

    private static void write(Browser browser, String page, String value) {
        browser.navigation().loadUrlAndWait(page);
        js(browser, "localStorage.setItem('k', '" + value + "'); document.cookie = 'c=" + value + "; max-age=3600; path=/'; 0");
    }

    private static List<String> names(Profiles profiles) {
        return profiles.list().stream().map(Profile::name).toList();
    }

    public static void main(String[] args) throws Exception {
        Path data = Path.of(args[0]).resolve("engine-data");
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] bytes = "<!doctype html><p>profiles".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        String page = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
        try {
            Engine engine = Engine.newInstance(EngineOptions.newBuilder(RenderingMode.OFF_SCREEN).userDataDir(data).build());
            Profiles profiles = engine.profiles();
            Profile defaults = profiles.defaultProfile();
            check("a new engine has only the default profile, which belongs to it", names(profiles).equals(List.of("default"))
                    && defaults.isDefault() && !defaults.isIncognito() && defaults.engine() == engine && profiles.defaultProfile() == defaults);

            Profile work = profiles.newProfile("work");
            Profile other = profiles.newProfile("other");
            Profile secret = profiles.newIncognitoProfile("secret");
            check("new profiles: named, incognito, belong to the engine", work.engine() == engine && !work.isDefault() && !work.isIncognito()
                    && secret.isIncognito() && !secret.isDefault() && secret.directory() == null);
            String hostLog = Files.readString(engine.directory().resolve("host.log"));
            check("the engine created both named profiles on disk (no in-memory fallback)", !hostLog.contains("Cannot create profile")
                    && work.directory().equals(data.toAbsolutePath().normalize().resolve("vlx-profile-work")));
            check("list(): default first, then the named ones by name, then the incognito one",
                    names(profiles).equals(List.of("default", "other", "work", "secret")));

            Browser workOne = work.newBrowser();
            Browser workTwo = work.newBrowser(RenderingMode.OFF_SCREEN);
            check("one profile, two browsers at the same time, in the engine's one process", work.browsers().equals(List.of(workOne, workTwo))
                    && workOne.hostProcessId() == engine.hostProcessId() && workTwo.hostProcessId() == engine.hostProcessId());
            write(workOne, page, "work-data");
            String sameProfile = seen(workTwo, page);
            System.out.println("OBSERVED second browser of the same profile: " + sameProfile);
            check("browsers of one profile share local storage and cookies at the same time", sameProfile.equals("work-data|c=work-data"));

            Browser otherBrowser = other.newBrowser();
            Browser defaultBrowser = engine.newBrowser();
            Browser secretBrowser = secret.newBrowser();
            check("engine.newBrowser() uses the default profile", defaults.browsers().equals(List.of(defaultBrowser)));
            String inOther = seen(otherBrowser, page);
            String inDefault = seen(defaultBrowser, page);
            String inSecret = seen(secretBrowser, page);
            System.out.println("OBSERVED other: " + inOther + ", default: " + inDefault + ", incognito: " + inSecret);
            check("other profiles see none of it: another named one, the default, the incognito one",
                    inOther.equals("null|none") && inDefault.equals("null|none") && inSecret.equals("null|none"));
            write(otherBrowser, page, "other-data");
            write(defaultBrowser, page, "default-data");
            write(secretBrowser, page, "secret-data");
            Browser secretTwo = secret.newBrowser();
            check("two browsers of the incognito profile share it too", seen(secretTwo, page).equals("secret-data|c=secret-data")
                    && seen(workTwo, page).equals("work-data|c=work-data"));

            Browser windowed = work.newBrowser(RenderingMode.HARDWARE_ACCELERATED);
            check("Profile.newBrowser(HARDWARE_ACCELERATED): windowed, same profile",
                    windowed.renderingMode() == RenderingMode.HARDWARE_ACCELERATED && windowed.profile() == work);
            windowed.close();
            check("an engine's profile cannot be used with Browser.launch", throwsType(IllegalArgumentException.class, () -> {
                try {
                    Browser.launch(BrowserOptions.builder().hostExecutable(BrowserOptions.defaultHostExecutable()).profile(work).build()).close();
                } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
            }));
            check("the default profile cannot be deleted: IllegalArgumentException (as 9.5.0)",
                    throwsType(IllegalArgumentException.class, () -> profiles.delete(defaults)));
            check("a profile with open browsers is not deleted", throwsType(IllegalStateException.class, () -> profiles.delete(work))
                    && names(profiles).contains("work"));

            Path workDirectory = work.directory();
            workOne.close();
            workTwo.close();
            check("closing a profile's browsers empties its list; the others keep running", work.browsers().isEmpty()
                    && js(otherBrowser, "String(1 + 1)").equals("2"));
            check("the named profile kept its data on disk", Files.isDirectory(workDirectory) && Files.list(workDirectory).findAny().isPresent());
            profiles.delete(work);
            // Windows: Chromium keeps a loaded profile's files open while the engine runs, so its directory is removed
            // when the engine closes (checked below); macOS and Linux remove it right away
            boolean windows = System.getProperty("os.name").startsWith("Windows");
            check("delete: the directory is gone (Windows: after the engine closes), list() no longer has it, it opens no browsers",
                    (windows || !Files.exists(workDirectory)) && !names(profiles).contains("work")
                            && throwsType(IllegalStateException.class, work::newBrowser));
            check("the incognito profile left no directory", !Files.exists(data.resolve("vlx-profile-secret")));
            engine.close();
            check("engine.close() closes the browsers of every profile", otherBrowser.isClosed() && defaultBrowser.isClosed()
                    && secretBrowser.isClosed() && secretTwo.isClosed() && other.browsers().isEmpty() && secret.browsers().isEmpty());
            check("the deleted profile's directory is gone after the engine has exited", goneSoon(workDirectory));

            Engine again = Engine.newInstance(EngineOptions.newBuilder(RenderingMode.OFF_SCREEN).userDataDir(data).build());
            try {
                Profiles reopened = again.profiles();
                check("after a restart on the same directory: the named profile is listed, the deleted and incognito ones are not",
                        names(reopened).equals(List.of("default", "other")));
                Profile otherAgain = reopened.list().get(1);
                String otherKept = seen(otherAgain.newBrowser(), page);
                String defaultKept = seen(again.newBrowser(), page);
                System.out.println("OBSERVED after restart: other " + otherKept + ", default " + defaultKept);
                check("after a restart each profile still has its own data", otherKept.equals("other-data|c=other-data")
                        && defaultKept.equals("default-data|c=default-data"));
            } finally {
                again.close();
            }
            check("Profiles.at keeps working without an engine", Profiles.at(Path.of(args[0]).resolve("plain")).defaultProfile().engine() == null);
        } finally {
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }

    /** The directory is gone within ten seconds (on Windows files still mapped or open are removed in the background). */
    private static boolean goneSoon(java.nio.file.Path directory) throws InterruptedException {
        for (long until = System.currentTimeMillis() + 10_000; System.currentTimeMillis() < until; Thread.sleep(200)) {
            if (!java.nio.file.Files.exists(directory)) return true;
        }
        return !java.nio.file.Files.exists(directory);
    }
}
