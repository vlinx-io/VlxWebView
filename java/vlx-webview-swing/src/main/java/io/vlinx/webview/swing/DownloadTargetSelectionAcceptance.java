package io.vlinx.webview.swing;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** Synthetic chooser/warning decision flow; does not cover native chooser UI or real directory permission checks. */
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
                throw new AssertionError("Available new target should not trigger a warning");
            }, () -> false);
            check("New target is selected directly without creating the file", fresh.equals(chosen) && !Files.exists(fresh));

            chosen = DownloadTargetSelection.choose(() -> calls.getAndIncrement() == 0 ? existing : fresh,
                    (path, warning) -> {
                        check("Existing target triggers an existence warning first", path.equals(existing)
                                && warning == DownloadTargetSelection.Warning.EXISTING_FILE);
                        return DownloadTargetSelection.Decision.RESELECT;
                    }, () -> false);
            check("Reselecting after existence warning chooses the new target", fresh.equals(chosen) && calls.get() == 2);

            chosen = DownloadTargetSelection.choose(() -> existing,
                    (path, warning) -> DownloadTargetSelection.Decision.OVERWRITE, () -> false);
            check("Overwrite decision does not write to the target prematurely", existing.equals(chosen)
                    && Files.readString(existing).equals("synthetic original"));

            chosen = DownloadTargetSelection.choose(() -> fresh, (path, warning) -> {
                check("Unwritable synthetic directory triggers a permission warning", warning == DownloadTargetSelection.Warning.UNWRITABLE_DIRECTORY);
                return DownloadTargetSelection.Decision.CANCEL;
            }, () -> false, path -> false);
            check("Canceling permission warning rejects the target", chosen == null);

            calls.set(0);
            chosen = DownloadTargetSelection.choose(
                    () -> calls.getAndIncrement() == 0 ? directory.resolve("absent/file.txt") : fresh,
                    (path, warning) -> {
                        check("Nonexistent directory triggers an unwritable warning", warning == DownloadTargetSelection.Warning.UNWRITABLE_DIRECTORY);
                        return DownloadTargetSelection.Decision.RESELECT;
                    }, () -> false);
            check("Reselecting after unavailable directory chooses an available target", fresh.equals(chosen) && calls.get() == 2);

            var cancelled = new AtomicBoolean();
            chosen = DownloadTargetSelection.choose(() -> { cancelled.set(true); return fresh; },
                    (path, warning) -> { throw new AssertionError("Should not warn after cancellation"); }, cancelled::get);
            check("Late chooser return is rejected for a canceled request", chosen == null);

            cancelled.set(false);
            chosen = DownloadTargetSelection.choose(() -> existing, (path, warning) -> {
                cancelled.set(true);
                return DownloadTargetSelection.Decision.OVERWRITE;
            }, cancelled::get);
            check("Late warning overwrite is rejected for a canceled request", chosen == null);

            calls.set(0);
            chosen = DownloadTargetSelection.choose(() -> { calls.incrementAndGet(); return fresh; },
                    (path, warning) -> DownloadTargetSelection.Decision.OVERWRITE, () -> true);
            check("Already canceled request does not open the chooser", chosen == null && calls.get() == 0);
            System.out.println("CHECKS=" + checks + " FAILURES=0");
        } finally {
            Files.deleteIfExists(existing);
            Files.deleteIfExists(fresh);
            Files.deleteIfExists(directory);
        }
    }
}
