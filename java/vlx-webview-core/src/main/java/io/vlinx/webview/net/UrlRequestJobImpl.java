package io.vlinx.webview.net;

import io.vlinx.webview.ObjectClosedException;
import io.vlinx.webview.protocol.BodyWriter;
import io.vlinx.webview.protocol.MessageType;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;

/**
 * Implementation of {@link UrlRequestJob}. Chunks written before the initial decision is sent to
 * the host are queued and flushed in order upon attachment; subsequent chunks are sent directly
 * and matched by stream ID on the host side.
 */
final class UrlRequestJobImpl implements UrlRequestJob {
    private static final AtomicLong NEXT_STREAM = new AtomicLong(1);

    final long streamId = NEXT_STREAM.getAndIncrement();
    final Options options;
    private final Id id = new JobIdValue(UUID.randomUUID().toString());
    /** Queued messages (type and payload) buffered before attachment to the host. */
    private final List<Object[]> queued = new ArrayList<>();
    private BiConsumer<Integer, byte[]> sender;
    private boolean closed;

    UrlRequestJobImpl(Options options) {
        this.options = Objects.requireNonNull(options, "options");
    }

    @Override public Id id() { return id; }

    @Override
    public synchronized void write(byte[] data) {
        Objects.requireNonNull(data, "data");
        ensureOpen();
        if (data.length > 0) emit(MessageType.URL_JOB_DATA, new BodyWriter().i64(streamId).bytes(data).toBytes());
    }

    @Override
    public synchronized void complete() {
        ensureOpen();
        closed = true;
        emit(MessageType.URL_JOB_END, new BodyWriter().i64(streamId).u8(1).toBytes());
    }

    @Override
    public synchronized void fail() {
        ensureOpen();
        closed = true;
        emit(MessageType.URL_JOB_END, new BodyWriter().i64(streamId).u8(0).toBytes());
    }

    /** Attaches the host sender after the decision reply is sent: flushes queued chunks and switches to direct sending. */
    synchronized void attach(BiConsumer<Integer, byte[]> sender) {
        this.sender = sender;
        for (Object[] message : queued) sender.accept((Integer) message[0], (byte[]) message[1]);
        queued.clear();
    }

    /** Discards this job when unused by the callback (e.g., answered {@code proceed} or threw an exception); subsequent calls treat it as closed. */
    synchronized void discard() {
        closed = true;
        queued.clear();
    }

    private void ensureOpen() {
        if (closed) throw new ObjectClosedException("this UrlRequestJob is already completed or failed");
    }

    private void emit(int type, byte[] body) {
        if (sender == null) {
            queued.add(new Object[]{type, body});
        } else {
            sender.accept(type, body);
        }
    }

    /** Extracts the MIME type from the {@code Content-Type} header, or returns an empty string if absent. */
    String mimeType() {
        String value = contentType();
        int semicolon = value.indexOf(';');
        return (semicolon < 0 ? value : value.substring(0, semicolon)).strip();
    }

    /** Extracts the charset from the {@code Content-Type} header, or returns an empty string if absent. */
    String charset() {
        for (String part : contentType().split(";")) {
            String text = part.strip();
            if (text.regionMatches(true, 0, "charset=", 0, 8)) return text.substring(8).replace("\"", "").strip();
        }
        return "";
    }

    private String contentType() {
        for (HttpHeader header : options.httpHeaders()) {
            if (header.name().equalsIgnoreCase("Content-Type")) return header.value();
        }
        return "";
    }
}
