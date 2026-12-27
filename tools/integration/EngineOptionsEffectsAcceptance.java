package io.vlinx.webview.integration;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.EngineOptions;
import io.vlinx.webview.RenderingMode;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;

/**
 * EngineOptions.newBuilder(RenderingMode) / renderingMode, the Google API key options and the DNS-over-HTTPS and DNS quick
 * check switches: values and validation as in the 9.5.0 jar, and their effect on a real host (its environment, the
 * engine's preferences).
 */
public final class EngineOptionsEffectsAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static boolean throwsType(Class<? extends Throwable> type, Runnable action) {
        try { action.run(); return false; } catch (RuntimeException e) { return type.isInstance(e); }
    }

    private static String run(String... command) throws Exception {
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String out = new String(process.getInputStream().readAllBytes());
        process.waitFor();
        return out;
    }

    /** Start a browser with these options; return the host's environment line and the two DNS preferences. */
    private static String[] observe(EngineOptions engine) throws Exception {
        Set<Long> before = new HashSet<>();
        ProcessHandle.current().children().forEach(p -> before.add(p.pid()));
        Browser browser = Browser.launch(BrowserOptions.builder().hostExecutable(BrowserOptions.defaultHostExecutable())
                .engine(engine).url("about:blank").size(300, 200).build());
        try {
            browser.navigation().loadUrlAndWait("data:text/html,<p>x");
            long host = ProcessHandle.current().children().filter(p -> !before.contains(p.pid()))
                    .filter(p -> p.info().command().orElse("").replace('\\', '/').matches(".*/vlxhost(\\.exe)?")).findFirst().orElseThrow().pid();
            return new String[]{environment(host),
                    browser.network().preferenceValue("dns_over_https.mode").get(),
                    browser.network().preferenceValue("proxy.quick_check_enabled").get()};
        } finally {
            browser.close();
        }
    }

    /** The host process's environment as one line (macOS); null where it can't be read from outside: Windows has no
     *  such interface, and on Linux Chromium's setproctitle writes the process title over the environment block. */
    private static String environment(long pid) throws Exception {
        if (!System.getProperty("os.name").startsWith("Mac")) return null;
        return run("ps", "eww", "-o", "command=", "-p", Long.toString(pid));
    }

    public static void main(String[] args) throws Exception {
        EngineOptions defaults = EngineOptions.newBuilder(RenderingMode.OFF_SCREEN).build();
        check("newBuilder(OFF_SCREEN): renderingMode() OFF_SCREEN", defaults.renderingMode() == RenderingMode.OFF_SCREEN);
        // Windowed rendering exists on every platform
        check("newBuilder(HARDWARE_ACCELERATED) is kept, null -> NPE",
                EngineOptions.newBuilder(RenderingMode.HARDWARE_ACCELERATED).build().renderingMode() == RenderingMode.HARDWARE_ACCELERATED
                        && throwsType(NullPointerException.class, () -> EngineOptions.newBuilder(null)));
        // 9.5.0 (checked against the jar): unset Google keys are empty, both DNS switches off
        check("defaults as in 9.5.0", defaults.googleApiKey().isEmpty() && defaults.googleDefaultClientId().isEmpty()
                && defaults.googleDefaultClientSecret().isEmpty() && !defaults.isDnsOverHttpsDisabled() && !defaults.isDnsQuickCheckDisabled());
        check("Google keys: null -> NPE, empty -> IAE (as in 9.5.0)",
                throwsType(NullPointerException.class, () -> EngineOptions.newBuilder(RenderingMode.OFF_SCREEN).googleApiKey(null))
                        && throwsType(IllegalArgumentException.class, () -> EngineOptions.newBuilder(RenderingMode.OFF_SCREEN).googleApiKey(""))
                        && throwsType(IllegalArgumentException.class, () -> EngineOptions.newBuilder(RenderingMode.OFF_SCREEN).googleDefaultClientId(""))
                        && throwsType(IllegalArgumentException.class, () -> EngineOptions.newBuilder(RenderingMode.OFF_SCREEN).googleDefaultClientSecret("")));
        EngineOptions set = EngineOptions.newBuilder(RenderingMode.OFF_SCREEN).googleApiKey("probe-key").googleDefaultClientId("probe-id")
                .googleDefaultClientSecret("probe-secret").disableDnsOverHttps().disableDnsQuickCheck().build();
        check("getters read back what was set", set.googleApiKey().equals(Optional.of("probe-key"))
                && set.googleDefaultClientId().equals(Optional.of("probe-id")) && set.googleDefaultClientSecret().equals(Optional.of("probe-secret"))
                && set.isDnsOverHttpsDisabled() && set.isDnsQuickCheckDisabled());

        String[] plain = observe(defaults);
        String[] configured = observe(set);
        System.out.println("OBSERVED defaults: DoH '" + plain[1] + "' quick check '" + plain[2] + "'; set: DoH '" + configured[1]
                + "' quick check '" + configured[2] + "'");
        if (configured[0] == null) System.out.println("SKIP Google keys in the host environment: another process's environment can't be read here");
        else check("Google keys reach the engine's process environment only when set",
                configured[0].contains("GOOGLE_API_KEY=probe-key") && configured[0].contains("GOOGLE_DEFAULT_CLIENT_ID=probe-id")
                        && configured[0].contains("GOOGLE_DEFAULT_CLIENT_SECRET=probe-secret") && !plain[0].contains("GOOGLE_API_KEY=probe-key")
                        && !plain[0].contains("GOOGLE_DEFAULT_CLIENT_ID=probe-id"));
        check("disableDnsOverHttps: the engine's DNS-over-HTTPS mode goes from automatic to off",
                plain[1].equals("automatic") && configured[1].equals("off"));
        check("disableDnsQuickCheck: the engine's quick check goes from true to false",
                plain[2].equals("true") && configured[2].equals("false"));
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
