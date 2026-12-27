package io.vlinx.webview.integration;

import io.vlinx.webview.logging.Level;
import io.vlinx.webview.logging.Logger;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Handler;
import java.util.logging.LogRecord;

/** Public logging gates and lazy suppliers in a private JVM; restores JUL configuration. */
public final class LoggerGateAcceptance {
    private static int checks;
    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        checks++; System.out.println("PASS " + name);
    }
    private static final class Memory extends Handler {
        final List<LogRecord> records = new ArrayList<>();
        public void publish(LogRecord r) { if (isLoggable(r)) records.add(r); }
        public void flush() {} public void close() {}
    }
    public static void main(String[] args) {
        Logger.level(); // Complete facade initialization before preserving JUL state.
        var jul = java.util.logging.Logger.getLogger("io.vlinx.webview");
        var oldLevel = jul.getLevel(); var oldHandlers = jul.getHandlers();
        boolean oldParents = jul.getUseParentHandlers(); var oldFilter = jul.getFilter();
        Memory memory = new Memory(); memory.setLevel(java.util.logging.Level.ALL);
        try {
            for (var handler : oldHandlers) jul.removeHandler(handler);
            jul.setUseParentHandlers(false); jul.setFilter(null); jul.addHandler(memory);
            int index = 0;
            for (Level level : Level.values()) {
                Logger.level(level);
                check("level round trip " + level, Logger.level() == level);
                check("five public gates " + level,
                        Logger.isErrorEnabled() == (index >= 1)
                        && Logger.isWarnEnabled() == (index >= 2)
                        && Logger.isInfoEnabled() == (index >= 3)
                        && Logger.isDebugEnabled() == (index >= 4)
                        && Logger.isTraceEnabled() == (index >= 5));
                index++;
            }
            AtomicInteger calls = new AtomicInteger();
            Logger.level(Level.ERROR);
            Logger.warn(new RuntimeException("synthetic"), () -> { calls.incrementAndGet(); return "filtered warning"; });
            Logger.debug(() -> { calls.incrementAndGet(); return "filtered debug"; });
            Logger.trace(() -> { calls.incrementAndGet(); return "filtered trace"; });
            check("filtered suppliers never evaluated", calls.get() == 0 && memory.records.isEmpty());
            Throwable error = new IllegalStateException("synthetic warning");
            Logger.level(Level.WARNING);
            Logger.warn(error, () -> { calls.incrementAndGet(); return "lazy warning"; });
            check("enabled warning evaluated once", calls.get() == 1 && memory.records.size() == 1);
            var record = memory.records.get(0);
            check("warning record message level and throwable", record.getLevel() == java.util.logging.Level.WARNING
                    && record.getMessage().equals("lazy warning") && record.getThrown() == error);
            Logger.level(Level.DEBUG); Logger.debug(() -> { calls.incrementAndGet(); return "lazy debug"; });
            check("enabled debug record", calls.get() == 2 && memory.records.size() == 2
                    && memory.records.get(1).getLevel() == java.util.logging.Level.FINE
                    && memory.records.get(1).getMessage().equals("lazy debug"));
            Logger.trace(() -> { calls.incrementAndGet(); return "filtered trace"; });
            check("debug level filters trace", calls.get() == 2 && memory.records.size() == 2);
            Logger.level(Level.TRACE); Logger.trace(() -> { calls.incrementAndGet(); return "lazy trace"; });
            check("enabled trace record", calls.get() == 3 && memory.records.size() == 3
                    && memory.records.get(2).getLevel() == java.util.logging.Level.FINER
                    && memory.records.get(2).getMessage().equals("lazy trace"));
            Logger.off();
            check("off public level", Logger.level() == Level.OFF);
            Logger.error("filtered"); Logger.warn("filtered"); Logger.info("filtered");
            Logger.debug(() -> { calls.incrementAndGet(); return "filtered"; });
            Logger.trace(() -> { calls.incrementAndGet(); return "filtered"; });
            check("off filters all and preserves laziness", calls.get() == 3 && memory.records.size() == 3);
        } finally {
            jul.removeHandler(memory);
            for (var handler : oldHandlers) jul.addHandler(handler);
            jul.setLevel(oldLevel); jul.setUseParentHandlers(oldParents); jul.setFilter(oldFilter);
        }
        check("JUL configuration restored", jul.getLevel() == oldLevel
                && jul.getUseParentHandlers() == oldParents && jul.getFilter() == oldFilter
                && java.util.Arrays.equals(jul.getHandlers(), oldHandlers));
        System.out.println("CHECKS=" + checks + " FAILURES=0");
        System.out.println("RESULT LOGGER_GATES_PASS");
    }
}
