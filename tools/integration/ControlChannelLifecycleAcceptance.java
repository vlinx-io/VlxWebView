package io.vlinx.webview.integration;

import io.vlinx.webview.protocol.ControlChannel;
import io.vlinx.webview.protocol.Message;
import io.vlinx.webview.protocol.MessageType;
import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Real local socket responses with a deliberately paused callback executor; no CEF or UI. */
public final class ControlChannelLifecycleAcceptance {
    private static int checks;
    private static void check(String name, boolean ok) {
        if (!ok) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }
    private static void readFully(SocketChannel peer, ByteBuffer buffer) throws IOException {
        while (buffer.hasRemaining()) {
            if (peer.read(buffer) < 0) throw new IOException("Synthetic peer closed");
        }
    }
    private static void reply(SocketChannel peer) throws IOException {
        ByteBuffer header = ByteBuffer.allocate(Message.HEADER_SIZE);
        readFully(peer, header);
        header.flip();
        header.getShort();
        int id = header.getInt();
        int length = header.getInt();
        readFully(peer, ByteBuffer.allocate(length));
        ByteBuffer response = ByteBuffer.allocate(Message.HEADER_SIZE);
        response.putShort((short) MessageType.OK).putInt(id).putInt(0).flip();
        while (response.hasRemaining()) peer.write(response);
    }
    private static Runnable next(BlockingQueue<Runnable> queue) throws InterruptedException {
        Runnable task = queue.poll(5, TimeUnit.SECONDS);
        if (task == null) throw new AssertionError("Response callback did not arrive");
        return task;
    }
    private static void scenario(boolean closeQueued) throws Exception {
        Path dir = Files.createTempDirectory(Path.of("/tmp"), "vlx-cc-");
        Path socket = dir.resolve("s");
        BlockingQueue<Runnable> callbacks = new LinkedBlockingQueue<>();
        CompletableFuture<Void> serverDone = new CompletableFuture<>();
        CountDownLatch releasePeer = new CountDownLatch(1);
        try (ServerSocketChannel server = ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
            server.bind(UnixDomainSocketAddress.of(socket));
            Thread responder = new Thread(() -> {
                try (SocketChannel peer = server.accept()) {
                    reply(peer);
                    if (!closeQueued) reply(peer);
                    serverDone.complete(null);
                    releasePeer.await(5, TimeUnit.SECONDS);
                } catch (Throwable error) {
                    serverDone.completeExceptionally(error);
                }
            }, "synthetic-control-peer");
            responder.setDaemon(true);
            responder.start();
            try (ControlChannel channel = ControlChannel.connect(socket, Duration.ofSeconds(3),
                    "control-lifecycle", callbacks::add, new ControlChannel.Handler() {
                        public void onEvent(Message event) { throw new AssertionError("Unexpected event"); }
                        public void onDisconnected(Throwable error) { }
                    })) {
                CompletableFuture<Message> first = channel.request(MessageType.FOCUS, new byte[0]);
                Runnable late = next(callbacks);
                check("response stays pending while callback is queued",
                        !first.isDone() && channel.diagnostics().pendingRequestCount() == 1);
                if (closeQueued) {
                    channel.close();
                    try {
                        first.get(5, TimeUnit.SECONDS);
                        throw new AssertionError("Close published success");
                    } catch (ExecutionException error) {
                        check("close fails queued response", error.getCause() instanceof IOException);
                    }
                    late.run();
                    check("late response cannot replace close terminal", first.isCompletedExceptionally());
                    check("close removes pending response", channel.diagnostics().pendingRequestCount() == 0);
                } else {
                    check("cancel queued request", first.cancel(false));
                    late.run();
                    check("late response keeps cancellation", first.isCancelled());
                    CompletableFuture<Message> second = channel.request(MessageType.FOCUS, new byte[0]);
                    next(callbacks).run();
                    check("later request receives its own response",
                            second.get(5, TimeUnit.SECONDS).type() == MessageType.OK);
                    check("completed requests leave no pending entries",
                            channel.diagnostics().pendingRequestCount() == 0);
                }
                serverDone.get(5, TimeUnit.SECONDS);
            } finally {
                releasePeer.countDown();
                server.close();
                responder.join(2000);
                check("synthetic peer thread exits", !responder.isAlive());
            }
        } finally {
            Files.deleteIfExists(socket);
            Files.delete(dir);
        }
    }
    public static void main(String[] args) throws Exception {
        scenario(false);
        scenario(true);
        System.out.println("RESULT " + checks + "/0");
    }
}
