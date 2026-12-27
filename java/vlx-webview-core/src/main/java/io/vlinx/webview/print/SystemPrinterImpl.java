package io.vlinx.webview.print;

import java.util.concurrent.CompletableFuture;

/** Implementation of a system printer that renders to a temporary PDF and submits it to the system print queue; see {@link SystemPrintQueue}. */
final class SystemPrinterImpl implements SystemPrinter<SystemPrinter.HtmlSettings> {
    private final SystemPrintQueue queue;
    private final SystemHtmlSettingsImpl settings = new SystemHtmlSettingsImpl();
    private final PrintJobImpl<SystemPrinter.HtmlSettings> job = new PrintJobImpl<>(settings);
    private volatile String printerName;

    SystemPrinterImpl(SystemPrintQueue queue) {
        this.queue = queue;
    }

    /** Returns the queue name (the destination name passed to {@code lp -d}). */
    @Override public String deviceName() { return queue.deviceName(); }

    /** Returns the human-readable printer name from CUPS {@code Description:}, falling back to the queue name if unavailable. */
    @Override
    public String printerName() {
        String name = printerName;
        if (name == null) {
            name = queue.deviceName();
            for (String line : PrintDevices.run("lpstat", "-l", "-p", queue.deviceName()).split("\n")) {
                String text = line.strip();
                if (text.startsWith("Description:") && !text.substring("Description:".length()).isBlank()) {
                    name = text.substring("Description:".length()).strip();
                    break;
                }
            }
            printerName = name;
        }
        return name;
    }

    @Override public Capabilities capabilities() { return queue.capabilities(); }

    @Override public PrintJob<SystemPrinter.HtmlSettings> printJob() { return job; }

    /** Prints using the settings committed via {@code apply()}, or defaults if {@code apply()} was not called. Completion indicates submission to the system queue, not physical paper output. */
    CompletableFuture<Void> start() {
        SettingsState state = settings.state.applied ? settings.state : new SettingsState();
        return queue.print(state.layout(), state.jobOptions()).handle((ok, error) -> {
            job.completed(error == null);
            return null;
        });
    }

    @Override
    public String toString() {
        return queue.toString();
    }
}
