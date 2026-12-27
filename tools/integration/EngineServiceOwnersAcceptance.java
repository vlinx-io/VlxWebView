package io.vlinx.webview.integration;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.Engine;
import io.vlinx.webview.RenderingMode;
import io.vlinx.webview.engine.EngineService;
import io.vlinx.webview.profile.Profile;
import io.vlinx.webview.profile.ProfileService;
import io.vlinx.webview.profile.Profiles;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * ProfileService.profile() and EngineService.engine(): every profile service names the profile it belongs to (taken
 * from a named and the default profile of an engine, and from a browser of each), Profiles names its engine; a browser
 * started on its own without a profile has services with no profile, and Profiles.at has no engine.
 * Argument: a scratch directory.
 */
public final class EngineServiceOwnersAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    /** The profile services reachable from a profile, by name. */
    private static Map<String, ProfileService> ofProfile(Profile profile) {
        return Map.ofEntries(Map.entry("network", profile.network()), Map.entry("cookieStore", profile.cookieStore()),
                Map.entry("proxy", profile.proxy()), Map.entry("httpCache", profile.httpCache()),
                Map.entry("httpAuthCache", profile.httpAuthCache()), Map.entry("permissions", profile.permissions()),
                Map.entry("downloads", profile.downloads()), Map.entry("zoomLevels", profile.zoomLevels()),
                Map.entry("extensions", profile.extensions()), Map.entry("plugins", profile.plugins()));
    }

    /** The profile services reachable from a browser, by name. */
    private static Map<String, ProfileService> ofBrowser(Browser browser) {
        return Map.ofEntries(Map.entry("network", browser.network()), Map.entry("cookieStore", browser.network().cookies()),
                Map.entry("proxy", browser.network().proxy()), Map.entry("httpCache", browser.httpCache()),
                Map.entry("httpAuthCache", browser.httpAuthCache()), Map.entry("permissions", browser.permissions()),
                Map.entry("downloads", browser.downloads()), Map.entry("zoomLevels", browser.zoom().zoomLevels()),
                Map.entry("extensions", browser.extensions()), Map.entry("passwordStore", browser.passwordStore()),
                Map.entry("spellChecker", browser.spellChecker()), Map.entry("mediaCasting", browser.mediaCasting()));
    }

    private static List<String> notOwnedBy(Map<String, ProfileService> services, Profile profile) {
        return services.entrySet().stream().filter(e -> e.getValue().profile() != profile).map(Map.Entry::getKey).sorted().toList();
    }

    public static void main(String[] args) throws Exception {
        Engine engine = Engine.newInstance(RenderingMode.OFF_SCREEN);
        try {
            Profiles profiles = engine.profiles();
            EngineService asService = profiles;
            check("EngineService.engine(): the engine's Profiles names the engine", asService.engine() == engine);
            Profile work = profiles.newProfile("work");
            Profile defaults = profiles.defaultProfile();
            List<String> workWrong = notOwnedBy(ofProfile(work), work);
            List<String> defaultWrong = notOwnedBy(ofProfile(defaults), defaults);
            System.out.println("OBSERVED profile services not naming their profile: work " + workWrong + ", default " + defaultWrong);
            check("ProfileService.profile(): each service taken from a profile names that profile (named and default)",
                    workWrong.isEmpty() && defaultWrong.isEmpty());

            Browser workBrowser = work.newBrowser();
            Browser defaultBrowser = engine.newBrowser();
            List<String> workBrowserWrong = notOwnedBy(ofBrowser(workBrowser), work);
            List<String> defaultBrowserWrong = notOwnedBy(ofBrowser(defaultBrowser), defaults);
            System.out.println("OBSERVED browser services not naming their profile: work " + workBrowserWrong + ", default " + defaultBrowserWrong);
            check("each service taken from a browser names the browser's profile",
                    workBrowserWrong.isEmpty() && defaultBrowserWrong.isEmpty());
            check("the password store of a profile names it too", work.passwordStore().profile() == work);
        } finally {
            engine.close();
        }
        Browser alone = Browser.launch(BrowserOptions.builder().hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(300, 200).build());
        try {
            check("a browser started on its own without a profile: its services have no profile",
                    ofBrowser(alone).values().stream().allMatch(service -> service.profile() == null));
        } finally {
            alone.close();
        }
        check("Profiles.at has no engine", Profiles.at(Path.of(args[0]).resolve("plain")).engine() == null);
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
