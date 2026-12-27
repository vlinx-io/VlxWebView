package io.vlinx.webview.print;

import java.util.List;
import java.util.Optional;

/** Printers available for a single print request. System printers are queried lazily on first access. */
final class PrintersImpl implements Printers<PdfPrinter.HtmlSettings, SystemPrinter.HtmlSettings> {
    private final PrintDevices devices;
    private final PdfPrinterImpl pdfPrinter;
    private volatile List<SystemPrinter<SystemPrinter.HtmlSettings>> list;
    private volatile Optional<SystemPrinter<SystemPrinter.HtmlSettings>> defaultPrinter;

    PrintersImpl(PrintDevices devices) {
        this.devices = devices;
        this.pdfPrinter = new PdfPrinterImpl(devices.pdfPrinter());
    }

    @Override public PdfPrinter<PdfPrinter.HtmlSettings> pdfPrinter() { return pdfPrinter; }

    @Override
    public synchronized List<SystemPrinter<SystemPrinter.HtmlSettings>> list() {
        if (list == null) {
            List<SystemPrintQueue> queues = devices.list();
            list = queues.stream().<SystemPrinter<SystemPrinter.HtmlSettings>>map(SystemPrinterImpl::new).toList();
            defaultPrinter = Optional.empty();
            for (int i = 0; i < queues.size(); i++) if (queues.get(i).isDefault()) defaultPrinter = Optional.of(list.get(i));
        }
        return list;
    }

    @Override
    public Optional<SystemPrinter<SystemPrinter.HtmlSettings>> defaultPrinter() {
        list();
        return defaultPrinter;
    }

    /** Returns whether the given printer belongs to this group. */
    boolean owns(Printer<?> printer) {
        return printer == pdfPrinter || (list != null && list.contains(printer));
    }
}
