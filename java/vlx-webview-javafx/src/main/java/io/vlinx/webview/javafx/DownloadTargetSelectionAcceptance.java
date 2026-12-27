package io.vlinx.webview.javafx;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** Synthetic chooser/warning decision flow acceptance; does not exercise native OS file choosers or real OS directory ACLs. */
public final class DownloadTargetSelectionAcceptance {
    private static int checks;
    private static void check(String label, boolean passed) {
        if (!passed) throw new AssertionError(label);
        checks++;
        System.out.println("PASS " + label);
    }

    public static void main(String[] args) throws Exception {
        Path directory = Files.createTempDirectory("vlx-download-target-");
        Path existing = Files.writeString(directory.resolve("existing.txt"), "synthetic original");
        Path fresh = directory.resolve("new.txt");
        try {
            var calls = new AtomicInteger();
            Path chosen = DownloadTargetSelection.choose(() -> fresh, (path, warning) -> {
                throw new AssertionError("Available new target must not trigger a warning");
            }, () -> false);
            check("New target is selected directly without creating the file", fresh.equals(chosen) && !Files.exists(fresh));

            chosen = DownloadTargetSelection.choose(() -> calls.getAndIncrement() == 0 ? existing : fresh,
                    (path, warning) -> {
                        check("Existing target triggers existence warning first", path.equals(existing)
                                && warning == DownloadTargetSelection.Warning.EXISTING_FILE);
                        return DownloadTargetSelection.Decision.RESELECT;
                    }, () -> false);
            check("Reselecting after existence warning chooses new target", fresh.equals(chosen) && calls.get() == 2);

            chosen = DownloadTargetSelection.choose(() -> existing,
                    (path, warning) -> DownloadTargetSelection.Decision.OVERWRITE, () -> false);
            check("Overwrite decision does not eagerly modify target file", existing.equals(chosen)
                    && Files.readString(existing).equals("synthetic original"));

            chosen = DownloadTargetSelection.choose(() -> fresh, (path, warning) -> {
                check("Synthetic unwritable directory triggers permission warning", warning == DownloadTargetSelection.Warning.UNWRITABLE_DIRECTORY);
                return DownloadTargetSelection.Decision.CANCEL;
            }, () -> false, path -> false);
            check("Cancelling permission warning rejects target", chosen == null);

            calls.set(0);
            chosen = DownloadTargetSelection.choose(
                    () -> calls.getAndIncrement() == 0 ? directory.resolve("absent/file.txt") : fresh,
                    (path, warning) -> {
                        check("Nonexistent directory triggers unwritable warning", warning == DownloadTargetSelection.Warning.UNWRITABLE_DIRECTORY);
                        return DownloadTargetSelection.Decision.RESELECT;
                    }, () -> false);
            check("Reselecting after unavailable directory chooses available target", fresh.equals(chosen) && calls.get() == 2);

            var cancelled = new AtomicBoolean();
            chosen = DownloadTargetSelection.choose(() -> { cancelled.set(true); return fresh; },
                    (path, warning) -> { throw new AssertionError("No warning should fire after revocation"); }, cancelled::get);
            check("Late chooser return does not accept revoked request", chosen == null);

            cancelled.set(false);
            chosen = DownloadTargetSelection.choose(() -> existing, (path, warning) -> {
                cancelled.set(true);
                return DownloadTargetSelection.Decision.OVERWRITE;
            }, cancelled::get);
            check("Late warning overwrite does not accept revoked request", chosen == null);

            calls.set(0);
            chosen = DownloadTargetSelection.choose(() -> { calls.incrementAndGet(); return fresh; },
                    (path, warning) -> DownloadTargetSelection.Decision.OVERWRITE, () -> true);
            check("Already revoked request does not open chooser", chosen == null && calls.get() == 0);
            System.out.println("CHECKS=" + checks + " FAILURES=0");
        } finally {
            Files.deleteIfExists(existing);
            Files.deleteIfExists(fresh);
            Files.deleteIfExists(directory);
        }
    }
}
