package io.vlinx.webview.media;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/**
 * Enumerates available cameras, microphones, and audio output devices on the machine, obtained via
 * {@code browser.mediaDevices()}. Corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.media.MediaDevices}.
 *
 * <h2>Queried Through the Active Page</h2>
 *
 * <p>CEF does <b>not</b> expose a native API for enumerating media devices, so this service
 * queries {@code navigator.mediaDevices.enumerateDevices()} inside the page -- which is backed by
 * the same internal Chromium device enumeration layer.
 *
 * <p>This entails two important caveats:
 *
 * <ul>
 *   <li><b>A page must already be loaded.</b> Querying while still on an initial blank page yields
 *       an empty list.</li>
 *   <li><b>{@link MediaDevice#id()} is an origin-scoped hash</b>: querying the same physical device
 *       under a different origin returns a different identifier to prevent cross-site tracking. To
 *       correlate the same device across origins, rely on {@link MediaDevice#name()} rather than
 *       the ID.</li>
 * </ul>
 *
 * <p>Regarding device labels: in standard browsers, {@code enumerateDevices()} returns empty
 * labels until camera or microphone permission has been granted. Depending on the platform, CEF
 * version, and off-screen rendering configuration, labels may or may not be populated prior to
 * permission grant. Do not assume either behavior: <b>always check whether the label is empty</b>,
 * and if needed, trigger {@code getUserMedia} in the page while granting permission via
 * {@code browser.permissions()}.
 *
 * <p>Note that CEF provides no hook equivalent to JxBrowser's {@code SelectMediaDeviceCallback};
 * device selection is handled internally by Chromium.
 */
public final class MediaDevices {

    /** Delimiters separating fields within a single device entry and entries within the serialized list. */
    private static final String FIELD_SEPARATOR = ",";
    private static final String DEVICE_SEPARATOR = ";";
    /** Sentinel value returned when zero devices are found, distinguishing an empty result from a pending Promise. */
    private static final String EMPTY_MARK = "vlx-none";

    private final Function<String, CompletableFuture<Object>> evaluator;

    /**
     * @param evaluator evaluates a JavaScript snippet in the current page and returns its result,
     *                  typically {@code browser::executeJavaScript}
     */
    public MediaDevices(Function<String, CompletableFuture<Object>> evaluator) {
        this.evaluator = evaluator;
    }

    /** Lists all media devices. */
    public CompletableFuture<List<MediaDevice>> list() {
        return list(null);
    }

    /**
     * Lists media devices of a specific category, or all devices if {@code type} is {@code null}.
     *
     * <p>Corresponds to JxBrowser's {@code list(MediaDeviceType)}.
     */
    public CompletableFuture<List<MediaDevice>> list(MediaDeviceType type) {
        // enumerateDevices() returns a Promise, and executeJavaScript returns the Promise handle
        // itself, so store the serialized outcome on window and poll that global variable.
        //
        // Device labels can contain arbitrary characters, so each field is percent-encoded with
        // encodeURIComponent before joining and decoded on the Java side to avoid delimiter collisions.
        String script = """
                window.__vlxDevices = null;
                navigator.mediaDevices.enumerateDevices().then(list => {
                  const text = list.map(d => d.kind
                          + ',' + encodeURIComponent(d.deviceId)
                          + ',' + encodeURIComponent(d.label)).join(';');
                  window.__vlxDevices = text === '' ? 'vlx-none' : text;
                }).catch(() => { window.__vlxDevices = 'vlx-none'; });
                """;
        return evaluator.apply(script)
                .thenCompose(ignored -> poll(0))
                .thenApply(raw -> parse(raw, type));
    }

    /** Polls the global result variable for up to 3 seconds. */
    private CompletableFuture<String> poll(int attempt) {
        if (attempt >= 30) {
            return CompletableFuture.completedFuture("");
        }
        return evaluator.apply("window.__vlxDevices").thenCompose(value -> {
            if (value != null) {
                return CompletableFuture.completedFuture(String.valueOf(value));
            }
            return CompletableFuture
                    .supplyAsync(() -> null,
                            CompletableFuture.delayedExecutor(100, TimeUnit.MILLISECONDS))
                    .thenCompose(ignored -> poll(attempt + 1));
        });
    }

    private static List<MediaDevice> parse(String raw, MediaDeviceType wanted) {
        if (raw == null || raw.isEmpty() || raw.equals(EMPTY_MARK)) {
            return List.of();
        }
        List<MediaDevice> devices = new ArrayList<>();
        for (String entry : raw.split(DEVICE_SEPARATOR)) {
            String[] parts = entry.split(FIELD_SEPARATOR, -1);
            if (parts.length < 3) {
                continue;
            }
            MediaDeviceType type = MediaDeviceType.fromKind(parts[0]);
            if (wanted != null && type != wanted) {
                continue;
            }
            devices.add(new MediaDevice(decode(parts[1]), decode(parts[2]), type));
        }
        return List.copyOf(devices);
    }

    private static String decode(String value) {
        return URLDecoder.decode(value, StandardCharsets.UTF_8);
    }
}
