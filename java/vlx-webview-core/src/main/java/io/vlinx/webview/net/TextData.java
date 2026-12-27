package io.vlinx.webview.net;

import java.util.Objects;

/** {@code text/plain} upload data, corresponding to JxBrowser's {@code com.teamdev.jxbrowser.net.TextData}. */
public interface TextData extends UploadData {

    static TextData of(String text) {
        return new UploadValues.Text(Objects.requireNonNull(text, "text"), null, null);
    }

    /** Returns the text payload. */
    String data();
}
