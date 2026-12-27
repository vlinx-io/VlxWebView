package io.vlinx.webview.quality;

import io.vlinx.webview.protocol.ControlChannel;
import io.vlinx.webview.protocol.Message;
import io.vlinx.webview.protocol.MessageType;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

/** Verifies terminal request reclamation via production read-only diagnostics; the original 23 protocol assertions remain independent. */
public final class ProtocolDiagnosticsProbe {
    private static int passed, failed;
    static void until(BooleanSupplier condition, String reason) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(10);
        ProtocolProbe.require(condition.getAsBoolean(), reason);
    }
    static void empty(ControlChannel channel) throws Exception {
        // Diagnostics are concurrent snapshots; wait within a bounded stability window for counts to reach zero rather than assuming atomic point-in-time consistency.
        until(() -> channel.diagnostics().pendingRequestCount() == 0 && channel.diagnostics().queuedMessageCount() == 0,
                "terminal requests remained pending or queued");
        var value = channel.diagnostics();
        ProtocolProbe.log("INFO", "event=diagnostics pending=%d queued=%d readerAlive=%s writerAlive=%s disconnected=%s",
                value.pendingRequestCount(), value.queuedMessageCount(), value.readerAlive(), value.writerAlive(), value.disconnected());
    }
    static void usable(ProtocolProbe.Peer peer) throws Exception {
        var pending = peer.channel.request(MessageType.NAVIGATE, new byte[0]); Message sent = peer.read();
        peer.send(MessageType.OK, sent.requestId(), 0, new byte[0]); pending.get(5, TimeUnit.SECONDS); empty(peer.channel);
    }
    static void test(String name, ProtocolProbe.Check operation) {
        long started = System.nanoTime();
        try { operation.run(); passed++; ProtocolProbe.log("INFO", "case=%s status=PASS durationMs=%d", name, (System.nanoTime()-started)/1_000_000); }
        catch (Throwable error) { failed++; ProtocolProbe.log("ERROR", "case=%s status=FAIL durationMs=%d", name, (System.nanoTime()-started)/1_000_000); error.printStackTrace(System.out); }
    }
    public static void main(String[] args) {
        test("diagnostics-cancel-256-and-late", () -> {
            try (var peer = new ProtocolProbe.Peer()) {
                List<CompletableFuture<Message>> requests = new ArrayList<>(); List<Integer> ids = new ArrayList<>();
                for (int i=0; i<256; i++) requests.add(peer.channel.request(MessageType.NAVIGATE, new byte[0]));
                for (int i=0; i<256; i++) ids.add(peer.read().requestId());
                ProtocolProbe.require(peer.channel.diagnostics().pendingRequestCount() == 256, "pending baseline count mismatch");
                for (var future : requests) ProtocolProbe.require(future.cancel(false), "request already completed before cancellation");
                empty(peer.channel);
                for (int id : ids) peer.send(MessageType.OK, id, 0, new byte[0]);
                usable(peer); ProtocolProbe.require(requests.stream().allMatch(CompletableFuture::isCancelled), "late response revived cancelled future");
            }
        });
        test("diagnostics-timeout-and-late", () -> {
            try (var peer = new ProtocolProbe.Peer()) {
                var future = peer.channel.request(MessageType.NAVIGATE, new byte[0]); Message sent = peer.read();
                future.orTimeout(50, TimeUnit.MILLISECONDS);
                try { future.get(5, TimeUnit.SECONDS); throw new AssertionError("request did not time out"); }
                catch (ExecutionException expected) { ProtocolProbe.require(expected.getCause() instanceof TimeoutException, "timeout error type mismatch"); }
                empty(peer.channel); peer.send(MessageType.OK, sent.requestId(), 0, new byte[0]); usable(peer);
                ProtocolProbe.require(future.isCompletedExceptionally(), "late response replaced timeout");
            }
        });
        test("diagnostics-close-pending-outbox-threads", () -> {
            try (var peer = new ProtocolProbe.Peer()) {
                List<CompletableFuture<Message>> futures = new ArrayList<>(); byte[] body = new byte[65536];
                // Peer does not read, creating real outbox backpressure; 4 MiB total payload with no request body logging.
                for (int i=0; i<64; i++) futures.add(peer.channel.request(MessageType.NAVIGATE, body));
                ProtocolProbe.require(peer.channel.diagnostics().pendingRequestCount() == 64, "pending close baseline mismatch");
                peer.channel.close();
                for (var future : futures) ProtocolProbe.boundedFailure(future);
                empty(peer.channel);
                until(() -> !peer.channel.diagnostics().readerAlive() && !peer.channel.diagnostics().writerAlive(), "closed IO threads did not exit");
                ProtocolProbe.require(peer.channel.diagnostics().disconnected(), "close did not enter disconnected state");
            }
        });
        ProtocolProbe.log("INFO", "event=summary passed=%d failed=%d unverified=0", passed, failed);
        System.exit(failed > 0 ? 1 : 0);
    }
}
