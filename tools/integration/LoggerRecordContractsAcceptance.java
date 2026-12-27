package io.vlinx.webview.integration;
import io.vlinx.webview.logging.Logger;
import io.vlinx.webview.logging.Level;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.logging.Handler;
import java.util.logging.LogRecord;

/** Public JUL client checks; no renderer, device or file sink. */
public final class LoggerRecordContractsAcceptance {
    private static final List<LogRecord> records = new ArrayList<>();
    private static int checks;
    private static void check(String label, boolean ok) {
        if (!ok) throw new AssertionError(label);
        checks++;
    }
    private static final Object parameter = new Object() {
        @Override public String toString() { throw new AssertionError("eager parameter formatting"); }
    };
    private static final Throwable thrown = new IllegalStateException("owned throwable");
    private static void one(String label, java.util.logging.Level level, String message,
                            Throwable error, Object param, Runnable call) {
        records.clear();
        call.run();
        check(label+" count", records.size()==1);
        LogRecord record=records.get(0);
        check(label+" level", record.getLevel()==level);
        check(label+" original message", record.getMessage().equals(message));
        check(label+" thrown identity", record.getThrown()==error);
        Object[] p=record.getParameters();
        check(label+" parameters", param==null ? p==null : p!=null && p.length==1 && p[0]==param);
    }
    public static void main(String[] args) {
        java.util.logging.Logger jul=java.util.logging.Logger.getLogger("io.vlinx.webview");
        java.util.logging.Level old=jul.getLevel();
        boolean parents=jul.getUseParentHandlers();
        Handler handler=new Handler() {
            @Override public void publish(LogRecord record) { records.add(record); }
            @Override public void flush() {}
            @Override public void close() {}
        };
        handler.setLevel(java.util.logging.Level.ALL);
        jul.setUseParentHandlers(false);
        jul.addHandler(handler);
        try {
            Logger.level(Level.TRACE);
            one("error message",java.util.logging.Level.SEVERE,"{0}",null,null,()->Logger.error("{0}"));
            one("error Object[]",java.util.logging.Level.SEVERE,"{0}",null,parameter,()->Logger.error("{0}",parameter));
            one("error thrown",java.util.logging.Level.SEVERE,"{0}",thrown,null,()->Logger.error("{0}",thrown));
            one("error thrown Object[]",java.util.logging.Level.SEVERE,"{0}",thrown,parameter,()->Logger.error("{0}",thrown,new Object[]{parameter}));
            one("info message",java.util.logging.Level.INFO,"{0}",null,null,()->Logger.info("{0}"));
            one("info Object[]",java.util.logging.Level.INFO,"{0}",null,parameter,()->Logger.info("{0}",parameter));
            one("warn message",java.util.logging.Level.WARNING,"{0}",null,null,()->Logger.warn("{0}"));
            one("warn Object[]",java.util.logging.Level.WARNING,"{0}",null,parameter,()->Logger.warn("{0}",parameter));
            one("warn thrown",java.util.logging.Level.WARNING,"{0}",thrown,null,()->Logger.warn("{0}",thrown));
            one("debug message",java.util.logging.Level.FINE,"{0}",null,null,()->Logger.debug("{0}"));
            one("debug thrown",java.util.logging.Level.FINE,"{0}",thrown,null,()->Logger.debug("{0}",thrown));
            one("debug Object[]",java.util.logging.Level.FINE,"{0}",null,parameter,()->Logger.debug("{0}",parameter));
            one("trace Object[]",java.util.logging.Level.FINER,"{0}",null,parameter,()->Logger.trace("{0}",parameter));
            AtomicInteger calls=new AtomicInteger();
            String detail=new String("detail");
            Supplier<String> supplier=()->{ calls.incrementAndGet(); return detail; };
            one("error thrown Supplier",java.util.logging.Level.SEVERE,"{0}",thrown,detail,()->Logger.error("{0}",thrown,supplier));
            // Fixed Code uses DEBUG here; public prose says ERROR. Keep this Code-only result separate.
            one("debug message Supplier Code",java.util.logging.Level.FINE,"{0}",null,detail,()->Logger.debug("{0}",supplier));
            check("Supplier enabled once per call",calls.get()==2);
            Object[] original = {parameter};
            Runnable[] callsWithArray = {
                ()->Logger.error("{} {0}", original), ()->Logger.info("{} {0}", original),
                ()->Logger.warn("{} {0}", original), ()->Logger.debug("{} {0}", original),
                ()->Logger.trace("{} {0}", original), ()->Logger.error("{} {0}", thrown, original)
            };
            for (Runnable call : callsWithArray) {
                records.clear(); call.run();
                check("Object[] identity and unformatted message", records.size()==1
                    && records.get(0).getParameters()==original && records.get(0).getMessage().equals("{} {0}"));
            }
            Logger.off(); records.clear();
            Logger.error("{0}",parameter); Logger.info("{0}",parameter); Logger.warn("{0}",parameter);
            Logger.debug("{0}",parameter); Logger.trace("{0}",parameter);
            Logger.error("{0}",thrown,supplier); Logger.debug("{0}",supplier);
            Logger.error("plain"); Logger.error("plain",thrown); Logger.error("plain",thrown,new Object[]{parameter});
            Logger.info("plain"); Logger.warn("plain"); Logger.warn("plain",thrown);
            Logger.debug("plain"); Logger.debug("plain",thrown);
            check("all 15 filtered records absent",records.isEmpty());
            check("filtered Supplier lazy",calls.get()==2);
            Logger.level(Level.TRACE);
            RuntimeException own=new RuntimeException("owned Supplier exception");
            try { Logger.error("{0}",thrown,()->{throw own;}); throw new AssertionError("error Supplier swallowed"); }
            catch (RuntimeException e) { check("error Supplier propagation",e==own); }
            try { Logger.debug("{0}",()->{throw own;}); throw new AssertionError("debug Supplier swallowed"); }
            catch (RuntimeException e) { check("debug Supplier propagation Code",e==own); }
            System.out.println("RESULT passed="+checks+" failed=0");
        } finally {
            jul.removeHandler(handler); jul.setUseParentHandlers(parents); jul.setLevel(old);
        }
    }
}
