package io.vlinx.webview.quality;

import io.vlinx.webview.*;
import io.vlinx.webview.dom.Document;
import io.vlinx.webview.js.JsPromise;
import io.vlinx.webview.scheme.SchemeResponse;
import java.lang.management.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Internal CEF integration workload. No toolkit window, Robot or automatic session restoration. */
public final class LifecycleProbe {
    private static final String BASE = "quality://fixture";
    private static final int OP_SECONDS = 10;
    private static final String PAGE = """
        <!doctype html><meta charset="utf-8"><title>quality</title>
        <p id="value">ready</p><canvas id="canvas" width="640" height="480"></canvas>
        <script>
        let frame = 0, active = true;
        function draw() { if (active) { const c = canvas.getContext('2d');
          c.fillStyle = `rgb(${frame % 255},64,128)`; c.fillRect(0,0,640,480); frame++; }
          requestAnimationFrame(draw); }
        draw(); window.qualityFrame = () => frame;
        window.qualityNetwork = async () => await (await fetch('/payload')).text();
        </script>
        """;
    private static int cycles, operations, hostFaults, rendererFaults, idleResumes;
    private static final Set<ProcessHandle> owned = ConcurrentHashMap.newKeySet();

    /** Measurement files are below this invocation's output, never its Profile or product channel. */
    private static final class MeasurementPhases {
        final Path directory;
        final String nonce;
        final long deadline;
        final Map<ProcessHandle,String> activeIdentities = new LinkedHashMap<>();
        long sequence, completed;
        String terminals = "";
        MeasurementPhases(Path directory) throws Exception {
            this.directory=directory;
            require(directory.isAbsolute() && Files.isDirectory(directory) && !Files.isSymbolicLink(directory),"invalid measurement directory");
            Properties control=read(directory.resolve("control.properties"));
            nonce=control.getProperty("nonce");
            require(nonce!=null && nonce.matches("[0-9a-f]{32}") && control.getProperty("holdMillis").equals("5000"),"invalid measurement control");
            long remaining=Long.parseLong(control.getProperty("deadlineUtcMillis"))-System.currentTimeMillis();
            require(remaining>0,"measurement command deadline already expired");
            deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(remaining);
        }
        Properties read(Path path) throws Exception {
            require(!Files.isSymbolicLink(path) && Files.isRegularFile(path),"invalid measurement marker");
            Properties p=new Properties(); try(var reader=Files.newBufferedReader(path)) { p.load(reader); } return p;
        }
        void captureTerminals() {
            terminals=activeIdentities.entrySet().stream().map(entry -> entry.getKey().pid()+"|"+entry.getValue()+"|"+entry.getKey().isAlive()).collect(java.util.stream.Collectors.joining(","));
        }
        void checkpoint(String phase,List<Browser> browsers) throws Exception {
            if(phase.equals("active-after-gc")) {
                Path request=directory.resolve("request.properties"); if(!Files.exists(request)) return;
                Properties p=read(request); require(nonce.equals(p.getProperty("nonce")),"measurement nonce mismatch");
                long requested=Long.parseLong(p.getProperty("sequence")); if(requested<=completed) return;
                require(requested==completed+1,"measurement sequence mismatch"); sequence=requested;
                activeIdentities.clear();
                for(Browser browser:browsers) remember(browser);
                for(ProcessHandle handle:owned) if(handle.isAlive()) activeIdentities.put(handle,handle.info().startInstant().map(Instant::toString).orElse("UNOBSERVED"));
            } else if(sequence<=completed) return;
            Path sample=directory.resolve(String.format(Locale.ROOT,"sample-%06d",sequence));
            require(Files.isDirectory(sample) && !Files.isSymbolicLink(sample),"measurement sample directory missing");
            String hosts=browsers.stream().map(browser -> Long.toString(browser.hostProcessId())).collect(java.util.stream.Collectors.joining(","));
            String ready="nonce="+nonce+"\nsequence="+sequence+"\nphase="+phase+"\ncycle="+cycles+"\npid="+ProcessHandle.current().pid()+"\nhostPids="+hosts+"\nterminals="+(phase.equals("closed-after-gc")?terminals:"")+"\nreadyUtc="+Instant.now()+"\n";
            Path temporary=sample.resolve(phase+".temporary");
            Files.writeString(temporary,ready,StandardOpenOption.CREATE_NEW); Files.move(temporary,sample.resolve(phase+".ready"),StandardCopyOption.ATOMIC_MOVE);
            log("INFO","event=measurement phase=%s cycle=%d sequence=%d status=READY",phase,cycles,sequence);
            long holdDeadline=Math.min(deadline,System.nanoTime()+TimeUnit.SECONDS.toNanos(5));
            Path ack=sample.resolve(phase+".ack");
            while(!Files.exists(ack)) {
                require(!Files.exists(sample.resolve("cancel")),"measurement cancelled with original data retained");
                require(System.nanoTime()<holdDeadline,"measurement phase hold exceeded fixed deadline");
                Thread.sleep(5);
            }
            Properties accepted=read(ack);
            require(nonce.equals(accepted.getProperty("nonce")) && Long.toString(sequence).equals(accepted.getProperty("sequence")) && phase.equals(accepted.getProperty("phase")),"measurement acknowledgement mismatch");
            log("INFO","event=measurement phase=%s cycle=%d sequence=%d status=ACKNOWLEDGED",phase,cycles,sequence);
            if(phase.equals("closed-after-gc")) completed=sequence;
        }
    }

    private static void log(String level, String format, Object... args) {
        System.out.printf("%s [%-5s] [system] %s%n",
                LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")),
                level, String.format(Locale.ROOT, format, args));
    }
    private static void require(boolean result, String message) { if(!result) throw new AssertionError(message); }
    private static <T> T await(CompletableFuture<T> future) throws Exception { return future.get(OP_SECONDS,TimeUnit.SECONDS); }
    private static void until(java.util.function.BooleanSupplier predicate, String reason) throws Exception {
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(OP_SECONDS);
        while(System.nanoTime()<deadline) {
            if(predicate.getAsBoolean()) return;
            Thread.sleep(20);
        }
        require(predicate.getAsBoolean(),reason);
    }
    private static void remember(Browser browser) {
        ProcessHandle.of(browser.hostProcessId()).ifPresent(host -> { owned.add(host); host.descendants().forEach(owned::add); });
    }
    private static void snapshot(String phase, List<Browser> browsers) throws Exception {
        for(Browser browser:browsers) remember(browser);
        long heap=ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
        var os=ManagementFactory.getOperatingSystemMXBean();
        long fd=os instanceof com.sun.management.UnixOperatingSystemMXBean unix ? unix.getOpenFileDescriptorCount() : -1;
        long mapped=ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class).stream().filter(pool -> pool.getName().equals("mapped")).mapToLong(BufferPoolMXBean::getMemoryUsed).sum();
        long gcCount=ManagementFactory.getGarbageCollectorMXBeans().stream().mapToLong(GarbageCollectorMXBean::getCollectionCount).filter(value -> value>=0).sum();
        long gcMillis=ManagementFactory.getGarbageCollectorMXBeans().stream().mapToLong(GarbageCollectorMXBean::getCollectionTime).filter(value -> value>=0).sum();
        log("INFO","event=resource phase=%s cycle=%d heapBytes=%d mappedBytes=%d fd=%d threads=%d liveOwnedProcesses=%d gcCollections=%d gcTimeMs=%d",
                phase,cycles,heap,mapped,fd,ManagementFactory.getThreadMXBean().getThreadCount(),owned.stream().filter(ProcessHandle::isAlive).count(),gcCount,gcMillis);
        for(Browser browser:browsers) {
            ProcessHandle host=ProcessHandle.of(browser.hostProcessId()).orElseThrow();
            log("INFO","event=process phase=%s instanceId=%s pid=%d parentPid=%d started=%s alive=%s shmBytes=%d sequence=%d",
                    phase,browser.instanceId(),host.pid(),host.parent().map(ProcessHandle::pid).orElse(-1L),
                    host.info().startInstant().map(Instant::toString).orElse("unavailable"),host.isAlive(),
                    Files.exists(browser.frameBuffer().file()) ? Files.size(browser.frameBuffer().file()) : -1,browser.frameBuffer().hostSequence());
            for(ProcessHandle child:host.descendants().toList())
                log("INFO","event=process phase=%s pid=%d parentPid=%d started=%s alive=%s",phase,child.pid(),child.parent().map(ProcessHandle::pid).orElse(-1L),child.info().startInstant().map(Instant::toString).orElse("unavailable"),child.isAlive());
        }
    }
    private static final class Instance implements AutoCloseable {
        final List<BrowserEvent> events = new CopyOnWriteArrayList<>();
        final AtomicInteger payloads = new AtomicInteger();
        final Browser browser;
        Instance(Path host, Path runtime, int index) throws Exception {
            BrowserOptions options=BrowserOptions.builder().hostExecutable(host).runtimeDirectory(runtime)
                    .url(BASE+"/page-"+index).size(640,480).deviceScaleFactor(1).frameRate(15)
                    .inheritHostOutput(true)
                    .startupTimeout(Duration.ofSeconds(30)).domTimeout(Duration.ofSeconds(OP_SECONDS))
                    .listener(events::add).schemeHandler("quality",request -> {
                        if(request.path().equals("/payload")) { payloads.incrementAndGet(); return SchemeResponse.text("quality-payload"); }
                        return SchemeResponse.html(PAGE);
                    }).build();
            Path socket=runtime.resolve(options.instanceId()).resolve("control.sock");
            log("INFO","event=launch instanceId=%s runtime=%s instanceSocketPathExample=%s instanceSocketUtf8BytesExample=%d actualSocketPath=UNOBSERVED inheritHostOutput=true",
                    options.instanceId(),runtime,socket,socket.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
            browser=Browser.launch(options);
            remember(browser);
            try { loaded(BASE+"/page-"+index); }
            catch(Throwable error) { close(); throw error; }
        }
        void loaded(String url) throws Exception {
            until(() -> events.stream().anyMatch(event -> event instanceof BrowserEvent.LoadFinished load && load.url().equals(url)),"page load did not finish");
            require(events.stream().noneMatch(event -> event instanceof BrowserEvent.LoadFailed),"page reported a load failure");
        }
        void navigate(String url) throws Exception { events.clear(); await(browser.navigate(url)); loaded(url); }
        void mixed(int value) throws Exception {
            require(browser.isAlive(),"host not alive during ordinary workload");
            navigate(BASE+"/page-"+value);
            Object js=await(browser.executeJavaScript("document.getElementById('value').textContent='value-"+value+"'; 40+2"));
            require(js instanceof Number number && number.intValue()==42,"JS result mismatch"); operations++;
            Document document=browser.mainFrame().flatMap(frame -> frame.document()).orElseThrow();
            require(document.findElementById("value").orElseThrow().textContent().equals("value-"+value),"public DOM result mismatch"); operations++;
            CompletableFuture<String> fetched=new CompletableFuture<>();
            try(JsPromise promise=(JsPromise)await(browser.executeJavaScript("qualityNetwork()"));
                JsPromise subscription=promise.then(args -> { fetched.complete(String.valueOf(args[0])); return null; },args -> { fetched.completeExceptionally(new IllegalStateException("fixture fetch rejected")); return null; })) {
                require(await(fetched).equals("quality-payload") && payloads.get()>0,"controlled scheme network response mismatch"); operations++;
            }
            await(browser.resize(640+(value%2)*16,480+(value%2)*16,1));
            FrameBuffer frames=browser.frameBuffer(); long sequence=frames.hostSequence();
            until(() -> browser.frameBuffer().hostSequence()>sequence,"animation did not update frame sequence");
            int[] pixels=new int[browser.frameBuffer().width()*browser.frameBuffer().height()];
            until(() -> browser.frameBuffer().poll(pixels),"paint could not be copied from shm"); operations++;
            require(Arrays.stream(pixels).anyMatch(pixel -> pixel!=0),"rendered frame is blank");
        }
        void idleResume() throws Exception {
            await(browser.executeJavaScript("active=false")); Thread.sleep(1000);
            await(browser.executeJavaScript("active=true")); long start=browser.frameBuffer().hostSequence();
            until(() -> browser.frameBuffer().hostSequence()>start,"idle workload failed to resume"); idleResumes++;
        }
        void rendererFault() throws Exception {
            events.clear(); browser.navigate("chrome://crash").whenComplete((result,error) -> {
                log("INFO","event=faultNavigation target=renderer completion=%s",error==null ? "acknowledged" : error.getClass().getSimpleName());
            });
            until(() -> events.stream().anyMatch(event -> event instanceof BrowserEvent.RenderProcessChanged changed && changed.state()==BrowserEvent.RenderProcessState.TERMINATED),"renderer termination not detected");
            require(browser.isAlive(),"renderer fault terminated host");
            navigate(BASE+"/recovered"); require(await(browser.executeJavaScript("40+2")) instanceof Number number && number.intValue()==42,"explicit renavigation failed"); rendererFaults++;
        }
        void hostFault() throws Exception {
            events.clear(); remember(browser);
            ProcessHandle handle=ProcessHandle.of(browser.hostProcessId()).orElseThrow();
            require(owned.contains(handle),"host is outside workload ownership");
            var pending=browser.executeJavaScript("new Promise(() => {})");
            // Returning a JS Promise is not an outstanding IPC request; use a batch of actual requests during termination.
            List<CompletableFuture<Object>> requests=new ArrayList<>();
            for(int i=0;i<32;i++) requests.add(browser.executeJavaScript("40+2"));
            require(handle.destroyForcibly(),"owned host termination failed");
            until(() -> events.stream().anyMatch(event -> event instanceof BrowserEvent.HostTerminated),"host termination not detected");
            require(events.stream().filter(event -> event instanceof BrowserEvent.HostTerminated).count()==1,"duplicate host termination event");
            for(var request:requests) { try { await(request); } catch(ExecutionException expected) { } }
            try { Object result=await(pending); if(result instanceof AutoCloseable closeable) closeable.close(); } catch(ExecutionException expected) { }
            try { await(browser.executeJavaScript("40+2")); throw new AssertionError("dead host accepted request"); }
            catch(ExecutionException expected) { }
            hostFaults++;
        }
        public void close() {
            remember(browser); Path directory=browser.instanceDirectory(); long start=System.nanoTime(); browser.close(); browser.close();
            require((System.nanoTime()-start)<TimeUnit.SECONDS.toNanos(8),"close exceeded fixed bound");
            require(!Files.exists(directory),"instance directory remains after close");
        }
    }
    public static void main(String[] args) throws Exception {
        if(args.length!=4 && args.length!=6 && args.length!=7) throw new IllegalArgumentException("host runtime durationSeconds instances [warmupCycles steadyCycles [measurementDirectory]]");
        Path host=Path.of(args[0]), runtime=Path.of(args[1]);
        long duration=Long.parseLong(args[2]); int instances=Integer.parseInt(args[3]);
        int warmup=args.length>=6 ? Integer.parseInt(args[4]) : 10;
        int steady=args.length>=6 ? Integer.parseInt(args[5]) : 10;
        MeasurementPhases sampling=args.length==7 ? new MeasurementPhases(Path.of(args[6])) : null;
        require(duration>=1 && instances>=2 && instances<=4,"invalid bounded workload parameters");
        require(warmup>=10 && warmup<=100 && steady>=10 && steady<=100,"baseline windows must each be 10..100 cycles");
        require(!Files.exists(runtime),"runtime directory must be new"); Files.createDirectories(runtime);
        long start=System.nanoTime(), deadline=start+TimeUnit.SECONDS.toNanos(duration); Instant started=Instant.now();
        log("INFO","event=start startedUtc=%s durationSeconds=%d instances=%d operationTimeoutSeconds=%d",started,duration,instances,OP_SECONDS);
        int exit=0; List<Instance> live=new ArrayList<>();
        try {
            do {
                log("INFO","event=phase phase=%s cycle=%d",cycles<warmup ? "warmup" : cycles<warmup+steady ? "steady" : "stress",cycles);
                for(int i=0;i<instances;i++) live.add(new Instance(host,runtime,i));
                List<Browser> browsers=live.stream().map(instance -> instance.browser).toList();
                snapshot("active-before-gc",browsers); System.gc(); Thread.sleep(500); snapshot("active-after-gc",browsers);
                if(sampling!=null) sampling.checkpoint("active-after-gc",browsers);
                for(Instance instance:live) instance.mixed(cycles);
                for(Instance instance:live) instance.idleResume();
                if(cycles>=warmup+steady && (cycles==warmup+steady || cycles%8==0)) { live.get(0).rendererFault(); live.get(1).hostFault(); }
                // The surviving instance remains usable after explicit renderer renavigation and the other host's exit.
                live.get(0).mixed(cycles+1000);
                for(Instance instance:live) instance.close(); live.clear();
                browsers=List.of();
                snapshot("closed-before-gc",List.of());
                until(() -> owned.stream().noneMatch(ProcessHandle::isAlive),"owned descendant remains after bounded closed stability window");
                try(var paths=Files.list(runtime)) { require(paths.findAny().isEmpty(),"runtime contains residual instance data"); }
                log("INFO","event=cleanup retiredProcessHandles=%d",owned.size());
                if(sampling!=null) sampling.captureTerminals();
                owned.clear();
                System.gc(); Thread.sleep(500); snapshot("closed-after-gc",List.of());
                if(sampling!=null) sampling.checkpoint("closed-after-gc",List.of());
                cycles++;
                log("INFO","event=cycle cycle=%d status=PASS elapsedSeconds=%d",cycles,(System.nanoTime()-start)/1_000_000_000);
            } while(System.nanoTime()<deadline);
            require(cycles>warmup+steady,"duration ended before warmup, steady and exception phases all completed");
            require(hostFaults>0 && rendererFaults>0 && idleResumes>0 && cycles>0,"required mixed phases did not execute");
        } catch(Throwable error) {
            exit=1; log("ERROR","event=workload status=FAIL cycle=%d",cycles); error.printStackTrace(System.out);
        } finally {
            for(Instance instance:live) { try { instance.close(); } catch(Throwable error) { exit=1; error.printStackTrace(System.out); } }
            // ProcessHandle identity retains the process start time; only remembered descendants of this workload are eligible.
            for(ProcessHandle process:owned) if(process.isAlive()) { process.destroyForcibly(); exit=1; }
            for(ProcessHandle process:owned) if(process.isAlive()) { try { process.onExit().get(5,TimeUnit.SECONDS); } catch(Exception error) { exit=1; error.printStackTrace(System.out); } }
            long seconds=(System.nanoTime()-start)/1_000_000_000;
            log(exit==0?"INFO":"ERROR","event=summary status=%s startedUtc=%s endedUtc=%s elapsedSeconds=%d cycles=%d operations=%d hostFaults=%d rendererFaults=%d idleResumes=%d continuous24h=%s",
                    exit==0?"PASS":"FAIL",started,Instant.now(),seconds,cycles,operations,hostFaults,rendererFaults,idleResumes,exit==0 && duration>=86400 && seconds>=86400);
            System.exit(exit);
        }
    }
}
