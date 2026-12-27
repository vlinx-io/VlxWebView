package io.vlinx.webview.javafx;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** Target validation and reselection loop for default downloads. Selects a target path without creating or overwriting files. */
final class DownloadTargetSelection {
    enum Warning { EXISTING_FILE, UNWRITABLE_DIRECTORY }
    enum Decision { OVERWRITE, RESELECT, CANCEL }

    private DownloadTargetSelection() {}

    static Path choose(Supplier<Path> chooser, BiFunction<Path, Warning, Decision> warning,
            BooleanSupplier cancelled) {
        return choose(chooser, warning, cancelled, Files::isWritable);
    }

    static Path choose(Supplier<Path> chooser, BiFunction<Path, Warning, Decision> warning,
            BooleanSupplier cancelled, Predicate<Path> writable) {
        while (!cancelled.getAsBoolean()) {
            Path selected = chooser.get();
            if (cancelled.getAsBoolean() || selected == null) return null;
            Path absolute = selected.toAbsolutePath();
            Path directory = absolute.getParent();
            Warning problem;
            try {
                if (directory == null || !Files.isDirectory(directory) || !writable.test(directory)
                        || Files.isDirectory(absolute)) problem = Warning.UNWRITABLE_DIRECTORY;
                else if (Files.exists(absolute)) problem = Warning.EXISTING_FILE;
                else return selected;
            } catch (SecurityException inaccessible) {
                problem = Warning.UNWRITABLE_DIRECTORY;
            }
            Decision decision = warning.apply(selected, problem);
            if (cancelled.getAsBoolean() || decision == null || decision == Decision.CANCEL) return null;
            if (problem == Warning.EXISTING_FILE && decision == Decision.OVERWRITE) return selected;
        }
        return null;
    }
}
