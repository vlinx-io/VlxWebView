package io.vlinx.webview.integration;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.nio.charset.StandardCharsets;

/** Synthetic failed host startup, preserving only this test's controlled diagnostics. */
public final class BrowserStartupDiagnosticAcceptance {
    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]);
        Files.createDirectory(root);
        Path host = root.resolve("synthetic-host.sh");
        Files.writeString(host, "#!/bin/sh\nprintf 'synthetic startup diagnostic\\n' >&2\nexit 17\n");
        if (!host.toFile().setExecutable(true, true)) throw new AssertionError("Cannot prepare owned host");
        BrowserOptions options = BrowserOptions.builder().hostExecutable(host)
                .runtimeDirectory(root.resolve("runtime")).instanceId("failure")
                .size(16, 16).startupTimeout(Duration.ofSeconds(3)).build();
        try {
            Browser.launch(options);
            throw new AssertionError("Synthetic host unexpectedly launched");
        } catch (IOException error) {
            Path failed = options.runtimeDirectory().resolve(options.instanceId());
            if (!error.getMessage().contains(failed.toString())) throw new AssertionError("Missing diagnostic path", error);
            if (error.getCause() == null || !error.getCause().getMessage().contains("exitCode=17")) {
                throw new AssertionError("Missing original exit", error);
            }
            if (!Files.readString(failed.resolve("host.log")).equals("synthetic startup diagnostic\n")) {
                throw new AssertionError("Startup log was lost or changed");
            }
            System.out.println("PASS failed startup retains original host diagnostic and exit17");
        }
        String oldHome = System.getProperty("user.home");
        String oldTemp = System.getProperty("java.io.tmpdir");
        Path longHome = root.resolve("\u4e2d\u6587 HOME \u542b\u7a7a\u683c " + "long-home-".repeat(15));
        Files.createDirectories(longHome);
        Path[] sockets = new Path[2];
        try {
            System.setProperty("user.home", longHome.toString());
            System.setProperty("java.io.tmpdir", longHome.toString());
            for (int i = 0; i < 2; i++) {
                Path probe = root.resolve("socket-" + i + ".txt");
                Path failingHost = root.resolve("long-home-host-" + i + ".sh");
                Files.writeString(failingHost, "#!/bin/sh\nfor arg do\ncase \"$arg\" in\n"
                        + "--vlx-socket-path=*) printf '%s' \"${arg#*=}\" > " + quote(probe.toString())
                        + ";;\nesac\ndone\nprintf 'synthetic startup diagnostic\\n' >&2\nexit 17\n");
                if (!failingHost.toFile().setExecutable(true, true)) throw new AssertionError("Cannot prepare owned host");
                BrowserOptions longOptions = BrowserOptions.builder().hostExecutable(failingHost)
                        .instanceId("long-failure-" + i).size(16, 16)
                        .startupTimeout(Duration.ofSeconds(3)).build();
                try {
                    Browser.launch(longOptions);
                    throw new AssertionError("Synthetic host unexpectedly launched");
                } catch (IOException expected) {
                    Path instance = longOptions.runtimeDirectory().resolve(longOptions.instanceId());
                    sockets[i] = Path.of(Files.readString(probe));
                    if (sockets[i].toString().getBytes(StandardCharsets.UTF_8).length > 103
                            || sockets[i].getParent().equals(instance)) throw new AssertionError("Long socket path was not relocated");
                    if (Files.exists(sockets[i].getParent())) throw new AssertionError("Owned socket directory not cleaned after exit");
                    if (!Files.readString(instance.resolve("host.log")).equals("synthetic startup diagnostic\n")) {
                        throw new AssertionError("Long HOME diagnostics changed");
                    }
                }
            }
            if (sockets[0].getParent().equals(sockets[1].getParent())) throw new AssertionError("Socket directories reused");
            System.out.println("PASS long Chinese HOME and temp preserve data paths with independent short sockets and cleanup");
        } finally {
            System.setProperty("user.home", oldHome);
            System.setProperty("java.io.tmpdir", oldTemp);
        }
        System.out.println("RESULT 2/0");
    }
    private static String quote(String value) { return "'" + value.replace("'", "'\\''") + "'"; }
}
