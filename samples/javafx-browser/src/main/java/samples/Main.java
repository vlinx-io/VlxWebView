package samples;

import javafx.application.Application;

/**
 * Application entry point. The main class cannot extend {@link Application} directly: when JavaFX is placed on the
 * classpath instead of the module path, launching an {@link Application} subclass directly fails with "JavaFX runtime
 * components are missing", so this launcher delegates to {@code Application.launch}.
 */
public final class Main {

    public static void main(String[] args) {
        Application.launch(JavaFxBrowser.class, args);
    }
}
