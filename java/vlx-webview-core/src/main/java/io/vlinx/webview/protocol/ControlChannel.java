package io.vlinx.webview.protocol;

import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Control-plane transport channel over a Unix domain socket.
 *
 * <p>Dedicated reader and writer threads own socket I/O; caller threads never touch the socket
 * directly. {@link #request} enqueues a message for the writer thread and returns immediately, while
 * the reader thread matches incoming responses by request ID and completes the corresponding
 * {@link CompletableFuture}. Both future completions and event callbacks are dispatched onto the
 * executor supplied at construction so the reader thread performs only I/O.
 *
 * <p>On disconnection (peer EOF, process termination, or I/O failure),
 * {@link Handler#onDisconnected} is invoked at most once and all pending requests are completed
 * exceptionally.
 */
public final class ControlChannel implements AutoCloseable {

    /** Channel callbacks for incoming events and disconnection, invoked on the callback executor. */
    public interface Handler {
        void onEvent(Message event);

        /** @param cause the failure cause on abnormal disconnect, or {@code null} on clean peer close */
        void onDisconnected(Throwable cause);
    }

    private static final Message WRITE_STOP = new Message(0, 0, new byte[0]);

    private final SocketChannel channel;
    private final Handler handler;
    private final Executor callbackExecutor;
    private final Map<Integer, Pending> pending = new ConcurrentHashMap<>();
    private final BlockingQueue<Message> outbox = new LinkedBlockingQueue<>();
    private final AtomicInteger nextRequestId = new AtomicInteger(1);
    private final AtomicBoolean disconnected = new AtomicBoolean();
    private volatile Disconnection disconnection;
    private final Thread readerThread;
    private final Thread writerThread;

    /**
     * Connects to the host's Unix domain socket, retrying until the timeout expires because the
     * socket file appears asynchronously while the host starts up.
     *
     * @param namePrefix thread name prefix used to distinguish I/O threads across multiple instances
     */
    public static ControlChannel connect(Path socketPath,
                                         Duration timeout,
                                         String namePrefix,
                                         Executor callbackExecutor,
                                         Handler handler) throws IOException {
        return connect(socketPath, timeout, namePrefix, callbackExecutor, handler, null, null);
    }

    /** Connects while monitoring {@code hostProcess} so early host termination fails immediately with exit code and startup diagnostics. */
    public static ControlChannel connect(Path socketPath,
                                         Duration timeout,
                                         String namePrefix,
                                         Executor callbackExecutor,
                                         Handler handler,
                                         Process hostProcess,
                                         Path startupError) throws IOException {
        long deadline = System.nanoTime() + timeout.toNanos();
        IOException last = null;
        while (System.nanoTime() < deadline) {
            if (hostProcess != null && !hostProcess.isAlive()) {
                String reason = "";
                if (startupError != null && java.nio.file.Files.isRegularFile(startupError)) {
                    try (var input = java.nio.file.Files.newInputStream(startupError)) {
                        reason = new String(input.readNBytes(8192), java.nio.charset.StandardCharsets.UTF_8)
                                .replace('\r', ' ').replace('\n', ' ');
                    } catch (IOException unavailable) {
                        // Report host exit even if the diagnostic file cannot be read, without masking startup failure.
                        reason = "Startup diagnostic file could not be read; check host output and sandbox environment.";
                    }
                }
                if (reason.isBlank()) {
                    reason = "Check the sandbox environment, matching CEF version, and runtime resources; see host output for details. The host will not automatically disable the sandbox.";
                }
                throw new IOException("Host exited before control channel was ready (exitCode="
                        + hostProcess.exitValue() + "): " + reason);
            }
            // Attempt connect directly rather than probing Files.exists first: on Windows, AF_UNIX
            // socket files are reparse points where Files.exists is unreliable. Before the host listens,
            // connect fails immediately at the cost of a single syscall.
            try {
                SocketChannel channel = SocketChannel.open(StandardProtocolFamily.UNIX);
                try {
                    channel.connect(UnixDomainSocketAddress.of(socketPath));
                } catch (IOException e) {
                    channel.close();
                    throw e;
                }
                return new ControlChannel(channel, namePrefix, callbackExecutor, handler);
            } catch (IOException e) {
                last = e;
            }
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted while waiting for host control channel", e);
            }
        }
        throw new IOException("Timed out waiting for host control channel: " + socketPath, last);
    }

    private ControlChannel(SocketChannel channel,
                           String namePrefix,
                           Executor callbackExecutor,
                           Handler handler) {
        this.channel = channel;
        this.handler = handler;
        this.callbackExecutor = callbackExecutor;
        this.readerThread = new Thread(this::readLoop, namePrefix + "-reader");
        this.writerThread = new Thread(this::writeLoop, namePrefix + "-writer");
        readerThread.setDaemon(true);
        writerThread.setDaemon(true);
        readerThread.start();
        writerThread.start();
    }

    /**
     * An in-flight request awaiting a response.
     *
     * @param inline {@code true} to complete directly on the reader thread instead of dispatching to the callback executor
     */
    private record Pending(CompletableFuture<Message> future, boolean inline) {
    }

    /** Sends a request whose returned future completes on the callback executor when the matching response arrives. */
    public CompletableFuture<Message> request(int type, byte[] body) {
        return request(type, body, false);
    }

    /**
     * Sends a request whose returned future is <b>completed directly on the reader thread</b> when
     * the response arrives.
     *
     * <p><b>Essential for synchronous APIs.</b> On the regular path, responses are queued onto the
     * callback executor before completing the future; if the caller is blocking on that same
     * executor thread waiting for the result, it would deadlock waiting on itself. Completing inline
     * on the reader thread wakes any waiting caller without deadlock.
     *
     * <p>Because completion stages attached to this future run on the reader thread, <b>use this
     * only when completion solely wakes a blocked waiter</b>. Attaching heavy continuations such as
     * {@code thenApply} would stall the reader thread and block the entire channel.
     */
    public CompletableFuture<Message> requestInline(int type, byte[] body) {
        return request(type, body, true);
    }

    private synchronized CompletableFuture<Message> request(int type, byte[] body, boolean inline) {
        CompletableFuture<Message> future = new io.vlinx.webview.protocol.UiAwareFuture<>();
        if (body.length > Message.MAX_BODY_SIZE) {
            future.completeExceptionally(new ProtocolException("Outbound message body exceeds 16 MiB limit"));
            return future;
        }
        if (disconnected.get()) {
            future.completeExceptionally(new IOException("Control channel disconnected"));
            return future;
        }
        int candidate;
        do { candidate = nextRequestId.getAndIncrement(); } while (candidate == 0 || pending.containsKey(candidate));
        final int id = candidate;
        Pending waiting = new Pending(future, inline);
        Message message = new Message(type, id, body);
        pending.put(id, waiting);
        future.whenComplete((value, error) -> {
            // Cancellation, caller timeout, or normal completion removes the pending entry.
            // Already-written requests cannot be recalled, but any late response will find no pending entry and be ignored.
            pending.remove(id, waiting);
            outbox.remove(message);
        });
        outbox.add(message);
        return future;
    }

    /**
     * Returns whether the current thread is this channel's reader thread.
     *
     * <p>Blocking on the reader thread for a response always deadlocks because the reader thread
     * itself is responsible for reading incoming responses. User code normally never runs on this
     * thread unless a direct/inline callback executor was supplied.
     */
    public boolean isReaderThread() {
        return Thread.currentThread() == readerThread;
    }

    private void readLoop() {
        ByteBuffer header = ByteBuffer.allocate(Message.HEADER_SIZE);
        try {
            while (true) {
                if (!readFully(header)) {
                    if (header.position() != 0) throw new ProtocolException("Connection closed after reading partial message header");
                    fail(null, "READ");          // Peer closed the connection cleanly
                    return;
                }
                header.flip();
                int type = header.getShort() & 0xFFFF;
                int requestId = header.getInt();
                int length = header.getInt();
                header.clear();
                if (length < 0 || length > Message.MAX_BODY_SIZE) {
                    throw new ProtocolException("Invalid message body length: " + length);
                }
                byte[] body = new byte[length];
                if (length > 0) {
                    ByteBuffer bodyBuffer = ByteBuffer.wrap(body);
                    if (!readFully(bodyBuffer)) {
                        fail(new ProtocolException("Connection closed after reading partial message body"), "READ");
                        return;
                    }
                }
                dispatch(new Message(type, requestId, body));
            }
        } catch (Exception e) {
            fail(e, "READ");
        }
    }

    private void dispatch(Message message) {
        if (MessageType.isResponse(message.type())) {
            if (message.requestId() == 0) throw new ProtocolException("Response request ID cannot be zero");
            Pending waiting = pending.get(message.requestId());
            if (waiting != null) {
                if (waiting.inline()) {
                    waiting.future().complete(message);
                } else {
                    // Retain the pending entry while queued so close/fail can still terminate it;
                    // CompletableFuture single-completion semantics and whenComplete cleanup ignore late responses after close.
                    callbackExecutor.execute(() -> waiting.future().complete(message));
                }
            }
            return;
        }
        if (!MessageType.isEvent(message.type()) || message.requestId() != 0) {
            throw new ProtocolException("Invalid host message type, direction, or request ID");
        }
        callbackExecutor.execute(() -> handler.onEvent(message));
    }

    /** Fills {@code buffer} completely, returning {@code false} if the peer reaches EOF. */
    private boolean readFully(ByteBuffer buffer) throws IOException {
        while (buffer.hasRemaining()) {
            if (channel.read(buffer) < 0) {
                return false;
            }
        }
        return true;
    }

    private void writeLoop() {
        try {
            while (true) {
                Message message = outbox.take();
                if (message == WRITE_STOP) {
                    return;
                }
                ByteBuffer buffer = ByteBuffer.allocate(Message.HEADER_SIZE + message.body().length);
                buffer.putShort((short) message.type());
                buffer.putInt(message.requestId());
                buffer.putInt(message.body().length);
                buffer.put(message.body());
                buffer.flip();
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            fail(e, "WRITE");
        }
    }

    /** Handles disconnection at most once: fails all waiting requests and notifies the handler. */
    private synchronized void fail(Throwable cause, String operation) {
        if (!disconnected.compareAndSet(false, true)) {
            return;
        }
        // Publish before waking requests: their finally blocks may call Browser.close
        // before the executor has delivered onDisconnected.
        disconnection = new Disconnection(operation,
                cause == null ? "EOF" : cause instanceof ProtocolException ? "PROTOCOL_ERROR"
                        : cause instanceof IOException ? "IO_ERROR" : "DISPATCH_ERROR",
                cause == null ? "" : cause.getClass().getName());
        IOException error = new IOException("Control channel disconnected", cause);
        // Wake waiting callers directly rather than routing through callbackExecutor: a synchronous
        // call may be blocked on an executor thread and would never wake if completion required that executor.
        pending.forEach((id, waiting) -> waiting.future().completeExceptionally(error));
        pending.clear();
        outbox.clear();
        outbox.add(WRITE_STOP);
        closeChannelQuietly();
        callbackExecutor.execute(() -> handler.onDisconnected(cause));
    }

    @Override
    public synchronized void close() {
        if (disconnected.compareAndSet(false, true)) {
            IOException error = new IOException("Control channel closed");
            pending.forEach((id, waiting) -> waiting.future().completeExceptionally(error));
            pending.clear();
            outbox.clear();
            outbox.add(WRITE_STOP);
        }
        closeChannelQuietly();
    }

    /** Read-only diagnostic snapshot; counts are concurrent snapshots without atomic cross-field consistency guarantees. */
    public Diagnostics diagnostics() {
        return new Diagnostics(pending.size(), (int) outbox.stream().filter(m -> m != WRITE_STOP).count(),
                readerThread.isAlive(), writerThread.isAlive(), disconnected.get());
    }

    public record Diagnostics(int pendingRequestCount, int queuedMessageCount,
                              boolean readerAlive, boolean writerAlive, boolean disconnected) { }

    /** Transport failure snapshot; local close has no failure snapshot. No payload or credentials. */
    public Disconnection disconnection() { return disconnection; }

    public record Disconnection(String operation, String kind, String errorClass) { }

    private void closeChannelQuietly() {
        try {
            channel.close();
        } catch (IOException ignored) {
            // Ignore close errors; the reader thread exits once the channel closes.
        }
    }
}
