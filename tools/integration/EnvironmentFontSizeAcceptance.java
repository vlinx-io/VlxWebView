package io.vlinx.webview.integration;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.frame.EditorCommand;
import io.vlinx.webview.os.Environment;
import io.vlinx.webview.os.EnvironmentException;
import io.vlinx.webview.ui.AbsoluteFontSize;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;
import java.util.logging.Handler;
import java.util.logging.LogRecord;

/** os.Environment against this machine and against faked system properties; AbsoluteFontSize through execCommand('fontSize') in a page. */
public final class EnvironmentFontSizeAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static boolean throwsType(Class<? extends Throwable> type, Runnable action) {
        try { action.run(); return false; } catch (RuntimeException e) { return type.isInstance(e); }
    }

    private static String message(Runnable action) {
        try { action.run(); return ""; } catch (RuntimeException e) { return String.valueOf(e.getMessage()); }
    }

    /** Run with os.name/os.version/os.arch faked, then restore them. */
    private static <T> T as(String name, String version, String arch, Supplier<T> body) {
        String n = System.getProperty("os.name"), v = System.getProperty("os.version"), a = System.getProperty("os.arch");
        System.setProperty("os.name", name);
        System.setProperty("os.version", version);
        System.setProperty("os.arch", arch);
        try {
            return body.get();
        } finally {
            System.setProperty("os.name", n);
            System.setProperty("os.version", v);
            System.setProperty("os.arch", a);
        }
    }

    public static void main(String[] args) throws Exception {
        // ---- this machine (macOS on Apple Silicon, Windows x64 or Linux x86_64; Java 17)
        System.out.println("OBSERVED os.name=" + System.getProperty("os.name") + " os.version=" + System.getProperty("os.version")
                + " os.arch=" + System.getProperty("os.arch") + " java=" + Runtime.version().feature());
        String os = System.getProperty("os.name");
        boolean mac = os.startsWith("Mac"), windows = os.startsWith("Windows"), linux = os.startsWith("Linux");
        boolean arm = System.getProperty("os.arch").startsWith("aarch64") || System.getProperty("os.arch").startsWith("arm");
        check("isMac / isWindows / isLinux on this machine", Environment.isMac() == mac && Environment.isWindows() == windows
                && Environment.isLinux() == linux);
        check("is64Bit / is32Bit / isArm on this 64-bit JVM", Environment.is64Bit() && !Environment.is32Bit() && Environment.isArm() == arm);
        check("isAppleSilicon asks the hardware", Environment.isAppleSilicon() == (mac && arm));
        check("isNativeImage false on a JVM", !Environment.isNativeImage());
        check("isWindows64: ProgramFiles(x86) exists only on 64-bit Windows", Environment.isWindows64() == windows);
        check("isSupported / checkEnvironment pass here", Environment.isSupported() && message(Environment::checkEnvironment).isEmpty());
        if (windows) {
            check("win32UserAppDataLocalDir on Windows is LOCALAPPDATA",
                    Environment.win32UserAppDataLocalDir().equals(java.util.Optional.of(Path.of(System.getenv("LOCALAPPDATA")))));
        } else {
            check("win32UserAppDataLocalDir outside Windows -> IllegalStateException",
                    message(Environment::win32UserAppDataLocalDir).equals("Unsupported operating system"));
        }
        check("userHomeDir", Environment.userHomeDir().equals(Path.of(System.getProperty("user.home"))));

        // ---- faked platforms
        check("Linux x86_64: isLinux, 64-bit, supported", as("Linux", "6.1", "x86_64",
                () -> Environment.isLinux() && Environment.is64Bit() && !Environment.isArm() && Environment.isSupported()));
        check("Linux x86: 32-bit, unsupported with the OS message", as("Linux", "6.1", "x86", () -> Environment.is32Bit() && !Environment.is64Bit()
                && !Environment.isSupported() && message(Environment::checkEnvironment).equals("Unsupported operating system. Supported OS: "
                + "Windows 10 and higher, Windows Server 2016 and higher, macOS 12.0 and higher, Linux 64-bit. Current OS: Linux, version: 6.1")));
        check("checkEnvironment throws EnvironmentException", as("Linux", "6.1", "i386",
                () -> throwsType(EnvironmentException.class, Environment::checkEnvironment)));
        check("Windows 10 supported, Windows 7 (6.1) not", as("Windows 10", "10.0", "amd64", Environment::isSupported)
                && !as("Windows 7", "6.1", "amd64", Environment::isSupported) && as("Windows 10", "10.0", "amd64", Environment::isWindows));
        check("macOS 12.0 supported, 11.7 not", as("Mac OS X", "12.0", "aarch64", Environment::isSupported)
                && !as("Mac OS X", "11.7", "aarch64", Environment::isSupported));
        check("arm (32-bit) counts as ARM", as("Linux", "6.1", "arm", () -> Environment.isArm() && !Environment.is64Bit()));
        System.setProperty("org.graalvm.nativeimage.imagecode", "runtime");
        boolean runtime = Environment.isNativeImage();
        System.setProperty("org.graalvm.nativeimage.imagecode", "buildtime");
        boolean buildtime = Environment.isNativeImage();
        System.clearProperty("org.graalvm.nativeimage.imagecode");
        check("isNativeImage only for the image runtime", runtime && !buildtime);

        List<String> logged = new CopyOnWriteArrayList<>();
        java.util.logging.Logger log = java.util.logging.Logger.getLogger("io.vlinx.webview");
        Handler capture = new Handler() {
            @Override public void publish(LogRecord record) { logged.add(java.text.MessageFormat.format(record.getMessage(), record.getParameters())); }
            @Override public void flush() { }
            @Override public void close() { }
        };
        log.addHandler(capture);
        Environment.traceEnvironment();
        log.removeHandler(capture);
        System.out.println("OBSERVED trace " + logged);
        check("traceEnvironment logs the OS, the Java runtime and the library version", logged.size() == 3
                && logged.get(0).startsWith(System.getProperty("os.name")) && logged.get(1).startsWith("Java " + System.getProperty("java.version"))
                && logged.get(1).contains("64-bit") && logged.get(2).startsWith("VlxWebView version: "));

        // ---- AbsoluteFontSize through the editor's fontSize command
        Browser browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(400, 300).build());
        try {
            browser.navigation().loadUrlAndWait("data:text/html,<div id=e contenteditable>word</div>");
            var frame = browser.mainFrame().orElseThrow();
            AbsoluteFontSize[] sizes = {AbsoluteFontSize.xxSmall(), AbsoluteFontSize.xSmall(), AbsoluteFontSize.small(), AbsoluteFontSize.medium(),
                    AbsoluteFontSize.large(), AbsoluteFontSize.xLarge(), AbsoluteFontSize.xxLarge(), AbsoluteFontSize.xxxLarge()};
            List<String> applied = new java.util.ArrayList<>();
            for (AbsoluteFontSize size : sizes) {
                frame.executeJavaScript("document.getElementById('e').innerHTML='word'; document.getElementById('e').focus();"
                        + " getSelection().selectAllChildren(document.getElementById('e')); true");
                frame.execute(EditorCommand.fontSize(size));
                Object html = frame.executeJavaScript("document.getElementById('e').innerHTML");
                applied.add(String.valueOf(html));
            }
            System.out.println("OBSERVED fontSize results " + applied);
            boolean ok = true;
            int[] expected = {1, 2, 3, 4, 5, 6, 7, 7};
            // Level 3 is the HTML default size, so Chromium leaves the text unwrapped.
            for (int i = 0; i < sizes.length; i++) {
                ok &= applied.get(i).equals(expected[i] == 3 ? "word" : "<font size=\"" + expected[i] + "\">word</font>");
            }
            check("AbsoluteFontSize factories: execCommand('fontSize') applies levels 1..7 (3 is the default; xxx-large caps at 7)", ok);
        } finally {
            browser.close();
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
