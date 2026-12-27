package io.vlinx.webview.integration;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.protocol.Message;
import io.vlinx.webview.protocol.MessageType;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Real owned transport failures, with queued callbacks and an independently exiting synthetic host. */
public final class BrowserRuntimeDiagnosticAcceptance {
    private static String quote(String value) { return "'" + value.replace("'", "'\\''") + "'"; }
    private static void read(SocketChannel socket, ByteBuffer buffer) throws Exception {
        while (buffer.hasRemaining()) if (socket.read(buffer) < 0) throw new AssertionError("Missing request");
    }
    private static void peer(String[] args) throws Exception {
        String mode = args[1];
        Path socket = null;
        for (String arg : args) if (arg.startsWith("--vlx-socket-path=")) socket = Path.of(arg.substring(18));
        if (socket == null) throw new AssertionError("Missing socket argument");
        System.out.println("synthetic runtime " + mode);
        try (ServerSocketChannel server = ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
            server.bind(UnixDomainSocketAddress.of(socket));
            try (SocketChannel client = server.accept()) {
                ByteBuffer header = ByteBuffer.allocate(Message.HEADER_SIZE);
                read(client, header); header.flip(); header.getShort(); int id = header.getInt();
                read(client, ByteBuffer.allocate(header.getInt()));
                if (mode.equals("protocol")) {
                    ByteBuffer bad = ByteBuffer.allocate(Message.HEADER_SIZE);
                    bad.putShort((short) MessageType.OK).putInt(id).putInt(-1).flip();
                    while (bad.hasRemaining()) client.write(bad);
                }
            }
        }
        System.exit(75);
    }
    public static void main(String[] args) throws Exception {
        if (args[0].equals("peer")) { peer(args); return; }
        Path root = Path.of(args[0]); Files.createDirectory(root);
        for (String mode : new String[] {"eof", "protocol"}) {
            Path host = root.resolve(mode + ".sh");
            String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
            Files.writeString(host, "#!/bin/sh\nexec " + quote(java) + " -cp "
                    + quote(System.getProperty("java.class.path")) + " " + BrowserRuntimeDiagnosticAcceptance.class.getName()
                    + " peer " + mode + " \"$@\"\n");
            if (!host.toFile().setExecutable(true, true)) throw new AssertionError("Cannot prepare host");
            BrowserOptions options = BrowserOptions.builder().hostExecutable(host)
                    .runtimeDirectory(root.resolve("runtime")).instanceId(mode).size(16, 16)
                    .callbackExecutor(new LinkedBlockingQueue<Runnable>()::add).startupTimeout(Duration.ofSeconds(3)).build();
            Browser browser = Browser.launch(options);
            try {
                browser.executeJavaScript("synthetic controlled request").get(3, TimeUnit.SECONDS);
                throw new AssertionError("Disconnected request succeeded");
            } catch (ExecutionException expected) {
                // Keep callback delivery paused: close must see the transport failure itself.
            } finally { browser.close(); }
            Path instance = options.runtimeDirectory().resolve(mode);
            if (Files.exists(instance)) throw new AssertionError("Stopped instance directory was retained");
            try (var entries = Files.list(options.runtimeDirectory())) {
                if (entries.findAny().isPresent()) throw new AssertionError("Runtime root contains diagnostic residue");
            }
            Path archiveRoot = root.resolve("runtime-diagnostics");
            Path archive;
            try (var entries = Files.list(archiveRoot)) {
                archive = entries.filter(path -> {
                    try {
                        return Files.readString(path.resolve("runtime-diagnostic.txt"))
                                .contains("instanceDirectory=" + instance + "\n");
                    } catch (java.io.IOException error) { throw new java.io.UncheckedIOException(error); }
                }).findFirst().orElseThrow(() -> new AssertionError("Missing external diagnostic archive"));
            }
            String log = Files.readString(archive.resolve("host.log"));
            String status = Files.readString(archive.resolve("runtime-diagnostic.txt"));
            String kind = mode.equals("eof") ? "EOF" : "PROTOCOL_ERROR";
            if (!log.equals("synthetic runtime " + mode + "\n") || !status.contains("hostExitCode=75\n")
                    || !status.contains("controlKind=" + kind + "\n") || !status.contains("hostAlive=false\n")) {
                throw new AssertionError("Lost or invented runtime diagnostic: " + status);
            }
            if (!status.contains("diagnosticArchive=" + archive + "\n")) {
                throw new AssertionError("Diagnostic archive association missing");
            }
            try (var children = Files.list(archive)) {
                if (children.count() != 2) throw new AssertionError("Diagnostic retained runtime payload files");
            }
            System.out.println("PASS " + mode + " archives original log/actual exit75 and clears runtime through finally close with queued callbacks");
        }
        System.out.println("RESULT 2/0");
    }
}
