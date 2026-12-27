package io.vlinx.webview.quality;

import io.vlinx.webview.FrameBuffer;
import io.vlinx.webview.protocol.*;
import io.vlinx.webview.protocol.ProtocolException;
import java.io.*;
import java.lang.management.*;
import java.net.*;
import java.nio.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Exercises the production public readers and channel with a controlled UNIX socket peer. */
public final class ProtocolProbe {
    private static int passed, failed, unverified;
    private static final int TIMEOUT_SECONDS = 5;
    @FunctionalInterface interface Check { void run() throws Exception; }
    static final class Unverified extends Exception { Unverified(String message) { super(message); } }

    static void log(String level, String format, Object... args) {
        System.out.printf("%s [%-5s] [system] %s%n",
                java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")),
                level, String.format(Locale.ROOT, format, args));
    }
    static void test(String name, Check check) {
        long start = System.nanoTime();
        try { check.run(); passed++; log("INFO", "case=%s status=PASS durationMs=%d", name, (System.nanoTime()-start)/1_000_000); }
        catch (Unverified error) { unverified++; log("WARN", "case=%s status=UNVERIFIED reason=%s", name, error.getMessage()); }
        catch (Throwable error) { failed++; log("ERROR", "case=%s status=FAIL durationMs=%d", name, (System.nanoTime()-start)/1_000_000); error.printStackTrace(System.out); }
    }
    static void require(boolean result, String reason) { if (!result) throw new AssertionError(reason); }
    static void boundedFailure(CompletableFuture<?> future) throws Exception {
        try { future.get(TIMEOUT_SECONDS, TimeUnit.SECONDS); throw new AssertionError("pending request completed successfully after disconnect"); }
        catch (ExecutionException expected) { require(expected.getCause() instanceof IOException, "disconnect must report IOException"); }
    }
    static void protocolFailure(Check operation) throws Exception {
        try { operation.run(); throw new AssertionError("malformed body was accepted"); }
        catch (ProtocolException expected) { /* The documented public error type is part of this check. */ }
    }

    static final class Peer implements AutoCloseable, ControlChannel.Handler {
        final Path directory = Files.createTempDirectory(Path.of(System.getProperty("quality.socketRoot", "/tmp")), "vlx-q-");
        final Path socket = directory.resolve("control.sock");
        final ServerSocketChannel server = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
        final ExecutorService executor = Executors.newSingleThreadExecutor();
        final BlockingQueue<Message> events = new LinkedBlockingQueue<>();
        final AtomicInteger disconnected = new AtomicInteger();
        final CompletableFuture<Throwable> disconnect = new CompletableFuture<>();
        final ControlChannel channel;
        final SocketChannel wire;
        Peer() throws IOException {
            server.bind(UnixDomainSocketAddress.of(socket));
            channel = ControlChannel.connect(socket, Duration.ofSeconds(TIMEOUT_SECONDS), "quality", executor, this);
            wire = server.accept();
        }
        public void onEvent(Message message) { events.add(message); }
        public void onDisconnected(Throwable cause) { disconnected.incrementAndGet(); disconnect.complete(cause); }
        void send(int type, int id, int length, byte[] body) throws IOException {
            ByteBuffer bytes = ByteBuffer.allocate(Message.HEADER_SIZE + body.length);
            bytes.putShort((short)type).putInt(id).putInt(length).put(body).flip();
            while (bytes.hasRemaining()) wire.write(bytes);
        }
        Message read() throws IOException {
            ByteBuffer header = ByteBuffer.allocate(Message.HEADER_SIZE);
            readFully(header); header.flip();
            int type=header.getShort() & 65535, id=header.getInt(), length=header.getInt();
            if (length < 0 || length > Message.MAX_BODY_SIZE) throw new IOException("unexpected outbound length");
            ByteBuffer body=ByteBuffer.allocate(length); readFully(body);
            return new Message(type,id,body.array());
        }
        void readFully(ByteBuffer buffer) throws IOException {
            while (buffer.hasRemaining()) if (wire.read(buffer) < 0) throw new EOFException();
        }
        public void close() throws Exception {
            channel.close(); wire.close(); server.close(); executor.shutdownNow();
            require(executor.awaitTermination(TIMEOUT_SECONDS,TimeUnit.SECONDS), "callback executor did not terminate");
            Files.deleteIfExists(socket); Files.delete(directory);
        }
    }

    static void readers() {
        test("reader-negative-string", () -> protocolFailure(() -> new BodyReader(new BodyWriter().i32(-1).toBytes()).string()));
        test("reader-truncated-string", () -> protocolFailure(() -> new BodyReader(new BodyWriter().i32(10).raw(new byte[1]).toBytes()).string()));
        test("reader-overflow-string", () -> protocolFailure(() -> new BodyReader(new BodyWriter().i32(Integer.MAX_VALUE).toBytes()).string()));
        test("reader-overflow-bytes", () -> protocolFailure(() -> new BodyReader(new BodyWriter().i32(Integer.MAX_VALUE).toBytes()).bytes()));
        test("reader-fixed-fields", () -> protocolFailure(() -> new BodyReader(new byte[7]).i64()));
        test("reader-independent-golden", () -> {
            byte[] vector = {0x12,0x34,0,0,0,3,'a',(byte)0xc3,(byte)0xa9};
            BodyReader reader = new BodyReader(vector);
            require(reader.u16()==0x1234 && reader.string().equals("aé"), "golden vector decoding mismatch");
            require(Arrays.equals(vector,new BodyWriter().u16(0x1234).string("aé").toBytes()), "golden vector encoding mismatch");
        });
    }
    static void channels() {
        for (int length : new int[]{-1,Message.MAX_BODY_SIZE+1}) test("channel-length-"+length, () -> {
            try(Peer peer=new Peer()) {
                CompletableFuture<Message> pending=peer.channel.request(MessageType.NAVIGATE,new byte[0]); peer.read();
                peer.send(MessageType.OK,1,length,new byte[0]);
                require(peer.disconnect.get(TIMEOUT_SECONDS,TimeUnit.SECONDS) instanceof ProtocolException,"invalid length missing protocol cause");
                boundedFailure(pending); require(peer.disconnected.get()==1,"duplicate disconnect");
            }
        });
        test("channel-truncated-body", () -> {
            try(Peer peer=new Peer()) {
                var pending=peer.channel.request(MessageType.NAVIGATE,new byte[0]); peer.read();
                peer.send(MessageType.OK,1,4,new byte[]{1}); peer.wire.shutdownOutput();
                require(peer.disconnect.get(TIMEOUT_SECONDS,TimeUnit.SECONDS) instanceof ProtocolException,"truncated body missing protocol cause");
                boundedFailure(pending);
            }
        });
        test("channel-truncated-header", () -> {
            try(Peer peer=new Peer()) {
                var pending=peer.channel.request(MessageType.NAVIGATE,new byte[0]); peer.read();
                peer.wire.write(ByteBuffer.wrap(new byte[]{1,1,0})); peer.wire.shutdownOutput();
                require(peer.disconnect.get(TIMEOUT_SECONDS,TimeUnit.SECONDS) instanceof ProtocolException,"partial header reported as clean EOF");
                boundedFailure(pending);
            }
        });
        test("channel-request-correlation", () -> {
            try(Peer peer=new Peer()) {
                var first=peer.channel.request(MessageType.NAVIGATE,new byte[0]);
                var second=peer.channel.requestInline(MessageType.EXECUTE_JS,new byte[0]);
                Message a=peer.read(), b=peer.read();
                peer.send(MessageType.OK,b.requestId()+100,0,new byte[0]);
                peer.send(MessageType.OK,b.requestId(),1,new byte[]{2});
                peer.send(MessageType.OK,a.requestId(),1,new byte[]{1});
                require(first.get(TIMEOUT_SECONDS,TimeUnit.SECONDS).body()[0]==1,"first reqId misrouted");
                require(second.get(TIMEOUT_SECONDS,TimeUnit.SECONDS).body()[0]==2,"second reqId misrouted");
            }
        });
        test("channel-maximum-body", () -> {
            try(Peer peer=new Peer()) {
                var pending=peer.channel.request(MessageType.NAVIGATE,new byte[0]); Message request=peer.read();
                byte[] bytes=new byte[Message.MAX_BODY_SIZE]; bytes[0]=17; bytes[bytes.length-1]=29;
                peer.send(MessageType.OK,request.requestId(),bytes.length,bytes);
                byte[] received=pending.get(TIMEOUT_SECONDS,TimeUnit.SECONDS).body();
                require(received.length==bytes.length && received[0]==17 && received[received.length-1]==29,"16MiB boundary corrupted");
            }
        });
        test("channel-command-as-event", () -> {
            try(Peer peer=new Peer()) {
                peer.send(MessageType.NAVIGATE,0,0,new byte[0]);
                require(peer.events.poll(300,TimeUnit.MILLISECONDS)==null,"peer command delivered as a browser event");
            }
        });
        test("channel-event-nonzero-reqId", () -> {
            try(Peer peer=new Peer()) {
                peer.send(MessageType.HOST_EXITING,51,0,new byte[0]);
                require(peer.events.poll(300,TimeUnit.MILLISECONDS)==null,"malformed event reqId delivered to application");
            }
        });
        test("channel-unknown-response", () -> {
            try(Peer peer=new Peer()) {
                var pending=peer.channel.request(MessageType.NAVIGATE,new byte[0]); Message request=peer.read();
                peer.send(0x01ff,request.requestId(),0,new byte[0]);
                Thread.sleep(300);
                require(!pending.isDone() || pending.isCompletedExceptionally(),"unknown response consumed a live request successfully");
                if(!pending.isDone()) { peer.send(MessageType.OK,request.requestId(),0,new byte[0]); pending.get(TIMEOUT_SECONDS,TimeUnit.SECONDS); }
            }
        });
        test("channel-close-pending-and-new", () -> {
            try(Peer peer=new Peer()) {
                var pending=peer.channel.request(MessageType.NAVIGATE,new byte[0]); peer.read();
                peer.channel.close(); boundedFailure(pending);
                boundedFailure(peer.channel.request(MessageType.NAVIGATE,new byte[0])); peer.channel.close();
            }
        });
        test("channel-concurrent-256", () -> {
            try(Peer peer=new Peer()) {
                ExecutorService callers=Executors.newFixedThreadPool(4);
                try {
                    List<Future<CompletableFuture<Message>>> submitted=new ArrayList<>();
                    for(int i=0;i<256;i++) submitted.add(callers.submit(() -> peer.channel.request(MessageType.NAVIGATE,new byte[0])));
                    List<Message> messages=new ArrayList<>();
                    for(int i=0;i<256;i++) messages.add(peer.read());
                    require(messages.stream().map(Message::requestId).distinct().count()==256,"duplicate concurrent reqId");
                    Collections.reverse(messages);
                    for(Message message:messages) peer.send(MessageType.OK,message.requestId(),0,new byte[0]);
                    for(var submittedFuture:submitted) submittedFuture.get(TIMEOUT_SECONDS,TimeUnit.SECONDS).get(TIMEOUT_SECONDS,TimeUnit.SECONDS);
                } finally { callers.shutdownNow(); require(callers.awaitTermination(TIMEOUT_SECONDS,TimeUnit.SECONDS),"callers did not terminate"); }
            }
        });
        test("channel-cancel-and-late-response", () -> {
            try(Peer peer=new Peer()) {
                var cancelled=peer.channel.request(MessageType.NAVIGATE,new byte[0]); Message a=peer.read();
                require(cancelled.cancel(true),"cancel failed");
                peer.send(MessageType.OK,a.requestId(),0,new byte[0]);
                var next=peer.channel.request(MessageType.NAVIGATE,new byte[0]); Message b=peer.read();
                peer.send(MessageType.OK,b.requestId(),0,new byte[0]); next.get(TIMEOUT_SECONDS,TimeUnit.SECONDS);
                require(cancelled.isCancelled(),"late response replaced cancellation");
            }
        });
        test("channel-repeat-close-64", () -> {
            long before=descriptors();
            for(int i=0;i<64;i++) try(Peer peer=new Peer()) { peer.channel.close(); peer.channel.close(); }
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
            while(Thread.getAllStackTraces().keySet().stream().anyMatch(thread -> thread.isAlive() && thread.getName().startsWith("quality-")) && System.nanoTime()<deadline) Thread.sleep(20);
            require(Thread.getAllStackTraces().keySet().stream().noneMatch(thread -> thread.isAlive() && thread.getName().startsWith("quality-")),"channel IO thread remains after close window");
            if(before<0 || descriptors()<0) throw new Unverified("FD metric unavailable on this platform");
            require(descriptors()-before<=2,"channel close retained FD handles");
        });
    }

    static long descriptors() {
        var bean=ManagementFactory.getOperatingSystemMXBean();
        return bean instanceof com.sun.management.UnixOperatingSystemMXBean unix ? unix.getOpenFileDescriptorCount() : -1;
    }
    static void snapshot(String phase) {
        String pools=ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class).stream()
                .map(pool -> pool.getName()+":"+pool.getCount()+":"+pool.getMemoryUsed()).reduce((a,b)->a+","+b).orElse("");
        log("INFO","event=resource phase=%s fd=%d threads=%d heapUsed=%d pools=%s",phase,descriptors(),ManagementFactory.getThreadMXBean().getThreadCount(),ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed(),pools);
    }
    static void frames() {
        test("shm-poll-and-torn-frame", () -> {
            Path file=Files.createTempFile("vlx-quality-", ".shm");
            FrameBuffer.createFile(file,2,2);
            try(FrameBuffer frame=FrameBuffer.open(file,2,2,2,2,1000)) {
                ByteBuffer bytes=ByteBuffer.allocate(32).order(ByteOrder.nativeOrder());
                bytes.putInt(1).putInt(2).putInt(2).putInt(1).putInt(0xff112233).putInt(2).putInt(3).putInt(4);
                Files.write(file,bytes.array()); int[] pixels=new int[4];
                require(frame.poll(pixels) && pixels[0]==0xff112233,"valid frame did not copy");
                require(!frame.poll(pixels),"unchanged sequence copied twice");
                bytes.putInt(0,3).putInt(12,2); Files.write(file,bytes.array());
                require(!frame.poll(pixels) && frame.tornFrames()==4,"torn frame did not stop after bounded retries");
                try { frame.poll(new int[3]); throw new AssertionError("undersized destination accepted"); }
                catch(IllegalArgumentException expected) { }
            }
            require(!Files.exists(file),"closed shm file remains");
        });
        test("shm-invalid-dimensions", () -> {
            Path file=Files.createTempFile("vlx-quality-", ".shm"); Files.write(file,new byte[32]);
            try {
                try(FrameBuffer frame=FrameBuffer.open(file,0,2,0,2,1000)) { throw new AssertionError("zero width accepted"); }
                catch(IllegalArgumentException | IOException expected) { }
            } finally { Files.deleteIfExists(file); }
        });
        test("shm-open-failure-fd-recovery", () -> {
            Path file=Files.createTempFile("vlx-quality-", ".shm"); Files.write(file,new byte[1]);
            long before=descriptors(); int rejected=0;
            try {
                for(int i=0;i<64;i++) {
                    try(FrameBuffer frame=FrameBuffer.open(file,2,2,2,2,1000)) { throw new AssertionError("short shm accepted"); }
                    catch(IOException expected) { rejected++; }
                }
                long after=descriptors(); snapshot("failed-map-before-gc");
                require(rejected==64,"not all short mappings rejected");
                if(before<0 || after<0) throw new Unverified("FD metric unavailable on this platform");
                require(after-before<=2,"failed mapping retained descriptors: before="+before+" after="+after);
            } finally { Files.deleteIfExists(file); }
        });
        test("shm-repeat-close-64", () -> {
            long before=descriptors();
            for(int i=0;i<64;i++) {
                Path file=Files.createTempFile("vlx-quality-", ".shm"); FrameBuffer.createFile(file,64,64);
                try(FrameBuffer frame=FrameBuffer.open(file,64,64,64,64,1000)) { require(frame.hostSequence()==0,"new file not cleared"); }
                require(!Files.exists(file),"closed file remains");
            }
            snapshot("normal-close-before-gc"); System.gc(); Thread.sleep(200); snapshot("normal-close-after-gc");
            if(before<0 || descriptors()<0) throw new Unverified("FD metric unavailable on this platform");
            require(descriptors()-before<=2,"normal close retained descriptors");
        });
    }
    public static void main(String[] args) throws Exception {
        log("INFO","event=start java=%s os=%s maxBody=%d header=%d timeoutSeconds=%d",System.getProperty("java.version"),System.getProperty("os.name"),Message.MAX_BODY_SIZE,Message.HEADER_SIZE,TIMEOUT_SECONDS);
        snapshot("start"); readers(); channels(); frames();
        System.gc(); Thread.sleep(300); snapshot("end-after-gc");
        log("INFO","event=summary passed=%d failed=%d unverified=%d",passed,failed,unverified);
        if(failed>0) System.exit(1);
        if(unverified>0) System.exit(2);
    }
}
