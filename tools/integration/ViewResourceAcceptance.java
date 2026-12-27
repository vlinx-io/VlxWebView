import io.vlinx.webview.ui.Bitmap;
import io.vlinx.webview.view.WidgetHolder;
import io.vlinx.webview.view.graphics.BitmapImage;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/** Headless verification for shared image and widget-holder contracts. */
public final class ViewResourceAcceptance {
    private static int checks;
    private static int failures;
    private static final class Image extends BitmapImage<Object> {
        private final Supplier<Object> factory;
        Image(Bitmap bitmap, Supplier<Object> factory) { super(bitmap); this.factory = factory; }
        protected Object createImage() { return factory.get(); }
        Bitmap source() { return bitmap(); }
    }
    private static final class Holder extends WidgetHolder<Object> {
        Holder(Object widget) { super(widget); }
        Object value() { return widget(); }
    }
    private static void check(String name, boolean ok) {
        checks++;
        if (!ok) failures++;
        System.out.println((ok ? "PASS " : "FAIL ") + name);
    }
    private static boolean throwsType(Class<? extends Throwable> type, Runnable action) {
        try { action.run(); return false; }
        catch (Throwable failure) { return type.isInstance(failure); }
    }
    public static void main(String[] args) throws Exception {
        Bitmap source = Bitmap.of(3, 2, new byte[24]);
        Object image = new Object();
        check("null bitmap rejected", throwsType(NullPointerException.class, () -> new Image(null, () -> image)));
        check("empty bitmap rejected", throwsType(IllegalArgumentException.class, () -> new Image(Bitmap.empty(), () -> image)));
        AtomicInteger calls = new AtomicInteger();
        Thread caller = Thread.currentThread();
        Thread[] conversionThread = new Thread[1];
        Image wrapped = new Image(source, () -> { calls.incrementAndGet(); conversionThread[0] = Thread.currentThread(); return image; });
        check("protected bitmap reference preserved", wrapped.source() == source);
        check("constructor does not trigger conversion", calls.get() == 0);
        Object first = wrapped.toolkitImage();
        check("first conversion runs on calling thread", conversionThread[0] == caller);
        check("repeated reads return the same image instance", first == image && wrapped.toolkitImage() == image);
        check("successful conversion is invoked once", calls.get() == 1);
        AtomicInteger concurrentCalls = new AtomicInteger();
        Object shared = new Object();
        Image concurrent = new Image(source, () -> { concurrentCalls.incrementAndGet(); return shared; });
        var executor = Executors.newFixedThreadPool(8);
        CountDownLatch ready = new CountDownLatch(8), start = new CountDownLatch(1);
        boolean consistent = true;
        try {
            List<java.util.concurrent.Future<Object>> results = new ArrayList<>();
            for (int i = 0; i < 8; i++) results.add(executor.submit(() -> { ready.countDown(); start.await(); return concurrent.toolkitImage(); }));
            if (!ready.await(2, TimeUnit.SECONDS)) throw new IllegalStateException("concurrency precondition timed out");
            start.countDown();
            for (var result : results) consistent &= result.get(2, TimeUnit.SECONDS) == shared;
        } finally {
            start.countDown(); executor.shutdownNow();
            if (!executor.awaitTermination(2, TimeUnit.SECONDS)) throw new IllegalStateException("verification threads did not terminate");
        }
        check("concurrent reads share a single successful conversion", consistent && concurrentCalls.get() == 1);
        AtomicInteger retries = new AtomicInteger();
        IllegalStateException original = new IllegalStateException("synthetic conversion failure");
        Image retry = new Image(source, () -> { if (retries.incrementAndGet() == 1) throw original; return image; });
        Throwable observed = null;
        try { retry.toolkitImage(); } catch (Throwable failure) { observed = failure; }
        check("conversion exception propagates unchanged", observed == original);
        check("conversion retries and caches after exception", retry.toolkitImage() == image && retry.toolkitImage() == image && retries.get() == 2);
        AtomicInteger nullCalls = new AtomicInteger();
        Image nullable = new Image(source, () -> nullCalls.incrementAndGet() == 1 ? null : image);
        check("null conversion result is returned as null", nullable.toolkitImage() == null);
        check("conversion retries and caches after null result", nullable.toolkitImage() == image && nullable.toolkitImage() == image && nullCalls.get() == 2);
        check("null widget rejected", throwsType(NullPointerException.class, () -> new Holder(null)));
        Object widget = new Object();
        check("protected widget reference preserved", new Holder(widget).value() == widget);
        System.out.println("CHECKS=" + checks + " FAILURES=" + failures);
        if (checks != 14 || failures != 0) throw new AssertionError("Shared resource holder contract verification failed");
    }
}
