package io.vlinx.webview.swt.demo;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.swt.BrowserCanvas;

import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Text;

import java.nio.file.Path;

/**
 * Interactive SWT browser demo window with navigation buttons, address bar, and web content view.
 *
 * <pre>
 * java -XstartOnFirstThread -Djava.awt.headless=true \
 *      -cp &lt;core&gt;:&lt;swt-module&gt;:&lt;swt-jar&gt; \
 *      -Dvlxwebview.host=&lt;path-to-vlxhost&gt; \
 *      io.vlinx.webview.swt.demo.SwtDemo [url]
 * </pre>
 *
 * <p><b>{@code -XstartOnFirstThread} is required on macOS</b> when creating an SWT {@link Display}.
 * Opens on a secondary monitor when available.
 */
public final class SwtDemo {

    private static final int WIDTH = 1100;
    private static final int HEIGHT = 760;

    private SwtDemo() {
    }

    public static void main(String[] args) throws Exception {
        Path host = BrowserOptions.defaultHostExecutable();
        if (host == null) {
            System.err.println("Host executable not found; specify via -Dvlxwebview.host=<path>");
            System.exit(2);
        }
        String url = args.length > 0 ? args[0] : "https://example.com";

        Display display = new Display();
        try {
            double scale = SwtScreen.secondary(display).getZoom() / 100.0;

            Browser browser = Browser.launch(BrowserOptions.builder()
                    .hostExecutable(host)
                    .url(url)
                    .size(WIDTH, HEIGHT - 40)
                    .deviceScaleFactor(scale)
                    .build());

            try {
                Shell shell = new Shell(display);
                shell.setText("VlxWebView SWT");
                shell.setLayout(new GridLayout(1, false));

                Composite bar = new Composite(shell, SWT.NONE);
                bar.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));
                bar.setLayout(new GridLayout(4, false));
                Button back = new Button(bar, SWT.PUSH);
                back.setText("←");
                Button forward = new Button(bar, SWT.PUSH);
                forward.setText("→");
                Button reload = new Button(bar, SWT.PUSH);
                reload.setText("⟳");
                Text address = new Text(bar, SWT.BORDER | SWT.SINGLE);
                address.setText(url);
                address.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));

                BrowserCanvas canvas = new BrowserCanvas(shell, browser);
                canvas.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));

                back.addListener(SWT.Selection, event -> browser.goBack());
                forward.addListener(SWT.Selection, event -> browser.goForward());
                reload.addListener(SWT.Selection, event -> browser.reload());
                address.addListener(SWT.DefaultSelection, event -> {
                    browser.navigate(address.getText());
                    canvas.setFocus();
                });

                browser.addListener(event -> {
                    if (display.isDisposed()) {
                        return;
                    }
                    if (event instanceof BrowserEvent.LoadStarted started) {
                        display.asyncExec(() -> {
                            if (!address.isDisposed()) {
                                address.setText(started.url());
                            }
                        });
                    } else if (event instanceof BrowserEvent.TitleChanged changed) {
                        display.asyncExec(() -> {
                            if (!shell.isDisposed()) {
                                shell.setText(changed.title() + " - VlxWebView SWT");
                            }
                        });
                    }
                });

                SwtScreen.place(shell, WIDTH, HEIGHT);
                shell.open();
                canvas.setFocus();
                canvas.start();

                while (!shell.isDisposed()) {
                    if (!display.readAndDispatch()) {
                        display.sleep();
                    }
                }
            } finally {
                try {
                    for (Shell open : display.getShells()) {
                        if (!open.isDisposed()) open.dispose();
                    }
                } finally {
                    browser.close();
                }
            }
        } finally {
            display.dispose();
        }
    }
}
