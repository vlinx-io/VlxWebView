package io.vlinx.webview;

import java.awt.event.KeyEvent;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** CEF-free verification of close-listener races and platform function-key mappings; does not prove real hardware or toolkit input. */
public final class ClosingKeyAcceptance {
    private static int checks;

    private static void check(String name, boolean condition) {
        if (!condition) throw new AssertionError(name);
        checks++;
        System.out.println("PASS " + name);
    }

    private static void drain(Queue<Runnable> queue) {
        Runnable task;
        while ((task = queue.poll()) != null) task.run();
    }

    public static void main(String[] args) throws Exception {
        Queue<Runnable> queue = new ConcurrentLinkedQueue<>();
        ClosingListeners listeners = new ClosingListeners(queue::add);
        AtomicInteger called = new AtomicInteger();
        listeners.register(called::incrementAndGet);
        listeners.begin(); listeners.begin();
        check("begin does not invoke callbacks inline", called.get() == 0);
        drain(queue);
        check("duplicate begin notifies only once", called.get() == 1);
        listeners.register(called::incrementAndGet);
        check("post-close registration still dispatches asynchronously", called.get() == 1);
        drain(queue);
        check("post-close registration does not miss notification", called.get() == 2);
        AutoCloseable cancelled = listeners.register(called::incrementAndGet);
        cancelled.close(); cancelled.close(); drain(queue);
        check("cancelling after dispatch and before execution is idempotent and effective", called.get() == 2);

        ClosingListeners before = new ClosingListeners(queue::add);
        AutoCloseable beforeToken = before.register(called::incrementAndGet);
        beforeToken.close(); before.begin(); drain(queue);
        check("unregistering before close skips notification", called.get() == 2);
        try {
            before.register(null);
            throw new AssertionError("null callback was accepted");
        } catch (NullPointerException expected) {
            check("null closing callback is rejected", true);
        }
        listeners.register(() -> { throw new IllegalStateException("Synthetic closing failure"); });
        listeners.register(called::incrementAndGet); drain(queue);
        check("exception in one callback does not block other notifications", called.get() == 3);

        var workers = Executors.newFixedThreadPool(2);
        try {
            for (int i = 0; i < 200; i++) {
                ClosingListeners racing = new ClosingListeners(queue::add);
                AtomicInteger count = new AtomicInteger();
                CountDownLatch start = new CountDownLatch(1);
                var register = workers.submit(() -> {
                    start.await();
                    return racing.register(count::incrementAndGet);
                });
                var terminate = workers.submit(() -> { start.await(); racing.begin(); return null; });
                start.countDown();
                AutoCloseable token = register.get(2, TimeUnit.SECONDS);
                terminate.get(2, TimeUnit.SECONDS);
                racing.begin(); drain(queue);
                if (count.get() != 1) throw new AssertionError("registration/close race " + i);
                token.close();
            }
            check("200 concurrent registration/close races each notify exactly once", true);
        } finally {
            workers.shutdownNow();
            if (!workers.awaitTermination(2, TimeUnit.SECONDS)) throw new AssertionError("race worker cleanup");
        }

        int[] windows = {0x64, 0x65, 0x66, 0x67, 0x68, 0x69, 0x6A, 0x6B, 0x6C, 0x6D, 0x6E, 0x76};
        int[] mac = {0x69, 0x6B, 0x71, 0x6A, 0x40, 0x4F, 0x50, 0x5A, 0xFFFF, 0xFFFF, 0xFFFF, 0xFFFF};
        for (int i = 0; i < 12; i++) {
            int awt = KeyEvent.VK_F13 + i;
            KeyTranslation translated = KeyTranslation.ofKeyCode(awt, KeyEvent.CHAR_UNDEFINED);
            check("F" + (13 + i) + " virtual key and function character", translated.windowsKeyCode() == 0x7C + i
                    && translated.character() == 0xF710 + i && translated.unmodifiedCharacter() == 0xF710 + i);
            check("F" + (13 + i) + " native key codes across three platforms", NativeKeyCodes.windowsFromSwing(awt) == windows[i]
                    && NativeKeyCodes.linuxFromSwing(awt) == 191 + i && NativeKeyCodes.macFromSwing(awt) == mac[i]);
        }
        KeyTranslation shift = KeyTranslation.ofKeyCode(KeyEvent.VK_SHIFT, KeyEvent.CHAR_UNDEFINED);
        check("modifier keys continue to produce zero character", shift.character() == 0 && shift.unmodifiedCharacter() == 0);
        check("F12 original mappings preserved", NativeKeyCodes.windowsFromSwing(KeyEvent.VK_F12) == 0x58
                && NativeKeyCodes.linuxFromSwing(KeyEvent.VK_F12) == 96
                && NativeKeyCodes.macFromSwing(KeyEvent.VK_F12) == 0x6F);
        System.out.println("RESULT " + checks + " PASS / 0 FAIL");
    }
}
