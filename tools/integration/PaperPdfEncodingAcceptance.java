package io.vlinx.webview.print;

import io.vlinx.webview.protocol.BodyReader;
import java.nio.file.Path;

/** Exercises the existing PDF settings encoder without a printer or host. */
public final class PaperPdfEncodingAcceptance {
    private static int checks;
    private static void check(String name, boolean ok) {
        if (!ok) throw new AssertionError(name);
        checks++;
    }
    public static void main(String[] args) {
        Path target = Path.of("owned-paper-encoding.pdf").toAbsolutePath();
        for (PaperSize paper : PaperSize.values()) {
            BodyReader body = new BodyReader(PdfPrintEngine.encode(target,
                    PageLayout.defaults().withPaperSize(paper)));
            check("target remains first field", body.string().equals(target.toString()));
            body.u8(); body.u8(); body.f64();
            check("paper width remains inches", body.f64() == paper.width() / 25400.0);
            check("paper height remains inches", body.f64() == paper.height() / 25400.0);
        }
        PaperSize custom = PaperSize.of(123456f, 234567f, PaperSize.Unit.MICRONS);
        BodyReader body = new BodyReader(PdfPrintEngine.encode(target,
                PageLayout.defaults().withPaperSize(custom).withOrientation(Orientation.LANDSCAPE)));
        body.string();
        check("landscape flag", body.u8() == 1);
        body.u8(); body.f64();
        check("unnamed custom width", body.f64() == 123456 / 25400.0);
        check("unnamed custom height", body.f64() == 234567 / 25400.0);
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
