package io.vlinx.webview.integration;

import io.vlinx.webview.EngineOptions;

/** Media routing default and encoding acceptance test; does not prove real receiver, casting, or Presentation API behavior. */
public final class EngineOptionsAcceptance {
    private static int checks;

    private static void check(String name, boolean condition) {
        if (!condition) throw new AssertionError(name);
        checks++;
        System.out.println("PASS " + name);
    }

    public static void main(String[] args) {
        check("media routing disabled by default", !EngineOptions.defaults().isMediaRoutingEnabled());
        check("default disabled state explicitly encoded", EngineOptions.defaults().encode().contains("no-media-routing=1"));
        EngineOptions.Builder builder = EngineOptions.builder().mediaRoutingEnabled(true);
        EngineOptions enabled = builder.build();
        check("explicitly enabled value is readable", enabled.isMediaRoutingEnabled());
        check("explicitly enabled overrides host default", enabled.encode().contains("no-media-routing=0"));
        check("builder default matches shared defaults", !EngineOptions.builder().build().isMediaRoutingEnabled());
        check("subsequent disable overrides prior enable", EngineOptions.builder().mediaRoutingEnabled(true)
                .mediaRoutingEnabled(false).build().encode().contains("no-media-routing=1"));
        builder.mediaRoutingEnabled(false);
        check("built options snapshot is unaffected by later builder mutations", enabled.isMediaRoutingEnabled()
                && !builder.build().isMediaRoutingEnabled());
        System.out.println("RESULT " + checks + " PASS / 0 FAIL");
    }
}
