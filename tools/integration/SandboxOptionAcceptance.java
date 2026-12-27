package io.vlinx.webview.integration;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.EngineOptions;
import io.vlinx.webview.SandboxProbe;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

/** EngineOptions.disableSandbox / isSandboxDisabled: the renderer reports whether it is sandboxed and whether it can read a local file. */
public final class SandboxOptionAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static SandboxProbe probe(EngineOptions engine, Path secret) throws Exception {
        Browser browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(400, 300).engine(engine).build());
        try {
            browser.navigation().loadUrlAndWait("data:text/html,<p>probe");
            return browser.probeSandbox(secret).get(20, TimeUnit.SECONDS);
        } finally {
            browser.close();
        }
    }

    public static void main(String[] args) throws Exception {
        Path dir = Files.createDirectories(Path.of(System.getProperty("user.home"), "Temp", "vlxb-sandbox"));
        Path secret = Files.writeString(dir.resolve("secret.txt"), "only readable outside the sandbox");
        check("isSandboxDisabled false by default", !EngineOptions.defaults().isSandboxDisabled());
        EngineOptions off = EngineOptions.builder().disableSandbox().build();
        check("disableSandbox / isSandboxDisabled", off.isSandboxDisabled());
        SandboxProbe normal = probe(EngineOptions.defaults(), secret);
        SandboxProbe unsandboxed = probe(off, secret);
        System.out.println("OBSERVED default " + normal + " disabled " + unsandboxed);
        check("default: the renderer is sandboxed and cannot read the local file",
                normal.state() == SandboxProbe.State.SANDBOXED && !normal.fileReadable());
        check("disableSandbox: the renderer is not sandboxed and can read the local file",
                unsandboxed.state() == SandboxProbe.State.NOT_SANDBOXED && unsandboxed.fileReadable());
        System.out.println("RESULT passed=" + checks + " failed=0");
    }

}
