package io.vlinx.webview.dom;

import java.util.Collection;
import java.util.List;

/**
 * An HTML {@code <input>} element.
 *
 * <p>Provides {@code isXxx()} predicates inspecting the effective {@code type} attribute, along
 * with checked-state and file-selection helpers.
 */
public class InputElement extends FormControlElement {

    InputElement(Dom dom, DomContext context, long handle, NodeType type, String nodeName) {
        super(dom, context, handle, type, nodeName);
    }

    /**
     * Returns the effective {@code type} of this input in lowercase (defaults to {@code "text"}
     * when omitted).
     *
     * <p>Named {@code inputType} because {@link Node#type()} returns the DOM {@link NodeType}.
     * Exposed directly so callers can inspect the input type without chaining multiple
     * {@code isXxx()} checks.
     */
    public String inputType() {
        return call(DomOps.INPUT_TYPE).asString();
    }

    /** Returns {@code true} if this is a plain text input ({@code type="text"}). */
    public boolean isText() {
        return "text".equals(inputType());
    }

    public boolean isCheckbox() {
        return "checkbox".equals(inputType());
    }

    public boolean isRadioButton() {
        return "radio".equals(inputType());
    }

    /** Returns {@code true} if this is a {@code type="text"} input field. */
    public boolean isTextField() {
        return "text".equals(inputType());
    }

    public boolean isEmailField() {
        return "email".equals(inputType());
    }

    public boolean isPasswordField() {
        return "password".equals(inputType());
    }

    public boolean isFile() {
        return "file".equals(inputType());
    }

    /** Returns {@code true} if this is a file input allowing multiple files. */
    public boolean isMultipleFile() {
        return isFile() && hasAttribute("multiple");
    }

    /** Returns {@code true} if this checkbox or radio button is checked. */
    public boolean isChecked() {
        requireCheckable();
        return call(DomOps.INPUT_CHECKED).asBoolean();
    }

    /** Checks this checkbox or radio button. */
    public void check() {
        requireCheckable();
        call(DomOps.SET_INPUT_CHECKED, DomValue.of(true));
    }

    /** Unchecks this checkbox or radio button. */
    public void uncheck() {
        requireCheckable();
        call(DomOps.SET_INPUT_CHECKED, DomValue.of(false));
    }

    private void requireCheckable() {
        String type = inputType();
        if (!"checkbox".equals(type) && !"radio".equals(type)) {
            throw new IllegalStateException("checked is only applicable to checkbox or radio inputs");
        }
    }

    /**
     * Returns the path of the first selected file (as supplied when selected, absolute or
     * relative), or an empty string if no file is selected. Retrieved via the engine's DevTools
     * protocol ({@code DOM.getFileInfo}); falls back to the file name for script-constructed
     * {@code File} objects without a backing filesystem path.
     *
     * @throws IllegalStateException if this is not a {@code type="file"} input or resides inside a
     *                               cross-origin child frame
     */
    public String file() {
        List<String> paths = paths();
        return paths.isEmpty() ? "" : paths.get(0);
    }

    /**
     * Returns the paths of all selected files, following the same rules as {@link #file()}.
     *
     * @throws IllegalStateException if this is not a {@code type="file"} input or resides inside a
     *                               cross-origin child frame
     */
    public Collection<String> files() {
        return List.copyOf(paths());
    }

    /**
     * Sets the selected files on this file input, replacing any previous selection. Uses the
     * engine's DevTools protocol ({@code DOM.setFileInputFiles}) so the page receives {@code input}
     * and {@code change} events just like a user file selection. Paths do not need to exist up
     * front; unreadable files fail later when the page attempts to read them.
     *
     * <p><b>Note:</b> Only file inputs in the main frame and same-origin child frames are supported.
     *
     * @throws NullPointerException     if {@code filePaths} or any element is {@code null}
     * @throws IllegalArgumentException if any path is empty or blank
     * @throws IllegalStateException    if this is not a {@code type="file"} input or resides inside
     *                                  a cross-origin child frame
     */
    public void file(String... filePaths) {
        java.util.Objects.requireNonNull(filePaths, "filePaths");
        for (String path : filePaths) {
            java.util.Objects.requireNonNull(path, "filePath");
            if (path.isBlank()) throw new IllegalArgumentException("file path must not be empty or blank");
        }
        requireFileInput();
        StringBuilder files = new StringBuilder("[");
        for (int i = 0; i < filePaths.length; i++) files.append(i == 0 ? "" : ",").append(json(filePaths[i]));
        files.append(']');
        withMarker(find -> {
            String element = objectId(find, "");
            try {
                dom.devTools("DOM.setFileInputFiles", "{\"files\":" + files + ",\"objectId\":" + json(element) + "}");
            } finally {
                release(element);
            }
            return null;
        });
    }

    private void requireFileInput() {
        String type = inputType();
        if (!"file".equals(type)) throw new IllegalStateException("not a file input: type=" + type);
    }

    /** Returns the paths of all selected files in selection order. */
    private List<String> paths() {
        requireFileInput();
        return withMarker(find -> {
            String count = dom.devTools("Runtime.evaluate", "{\"expression\":" + json(find + ".files.length") + ",\"returnByValue\":true}");
            java.util.regex.Matcher value = java.util.regex.Pattern.compile("\"value\"\\s*:\\s*(\\d+)").matcher(count);
            if (!value.find()) throw new IllegalStateException("this file input is in a cross-origin frame, which is not supported");
            List<String> paths = new java.util.ArrayList<>();
            for (int i = 0, n = Integer.parseInt(value.group(1)); i < n; i++) {
                String file = objectId(find, ".files[" + i + "]");
                try {
                    String path = stringField(dom.devTools("DOM.getFileInfo", "{\"objectId\":" + json(file) + "}"), "path");
                    if (path.isEmpty()) {
                        path = stringField(dom.devTools("Runtime.evaluate", "{\"expression\":" + json(find + ".files[" + i + "].name")
                                + ",\"returnByValue\":true}"), "value");
                    }
                    paths.add(path);
                } finally {
                    release(file);
                }
            }
            return paths;
        });
    }

    /**
     * Tags this element with a temporary attribute, passes {@code body} a JS expression that
     * locates it via DevTools across the main frame and same-origin child frames (evaluating to
     * {@code null} if cross-origin), and removes the temporary attribute afterward.
     */
    private <T> T withMarker(java.util.function.Function<String, T> body) {
        String token = java.util.UUID.randomUUID().toString();
        putAttribute(FILE_TARGET_ATTRIBUTE, token);
        try {
            return body.apply("(function(){var t=" + json(token) + ";function f(d){var e=d.querySelector('[" + FILE_TARGET_ATTRIBUTE
                    + "=\"'+t+'\"]');if(e)return e;var fr=d.querySelectorAll('iframe,frame');for(var i=0;i<fr.length;i++){"
                    + "try{var c=fr[i].contentDocument;if(c){var r=f(c);if(r)return r;}}catch(x){}}return null;}return f(document);})()");
        } finally {
            removeAttribute(FILE_TARGET_ATTRIBUTE);
        }
    }

    /** Evaluates {@code find + suffix} via DevTools and returns the resulting remote {@code objectId}. */
    private String objectId(String find, String suffix) {
        String result = dom.devTools("Runtime.evaluate", "{\"expression\":" + json(find + suffix) + "}");
        String id = stringField(result, "objectId");
        if (id.isEmpty()) throw new IllegalStateException("this file input is in a cross-origin frame, which is not supported");
        return id;
    }

    private void release(String objectId) {
        dom.devTools("Runtime.releaseObject", "{\"objectId\":" + json(objectId) + "}");
    }

    /** Extracts and JSON-unescapes the first string field named {@code field} from a DevTools JSON payload, or {@code ""} if absent. */
    private static String stringField(String json, String field) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"" + field + "\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(json);
        if (!m.find()) return "";
        String raw = m.group(1);
        StringBuilder out = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c != '\\' || i + 1 >= raw.length()) {
                out.append(c);
                continue;
            }
            char e = raw.charAt(++i);
            switch (e) {
                case 'n' -> out.append('\n');
                case 't' -> out.append('\t');
                case 'r' -> out.append('\r');
                case 'b' -> out.append('\b');
                case 'f' -> out.append('\f');
                case 'u' -> {
                    out.append((char) Integer.parseInt(raw.substring(i + 1, i + 5), 16));
                    i += 4;
                }
                default -> out.append(e);
            }
        }
        return out.toString();
    }

    /** Temporary marker attribute used to locate file input elements via DevTools. */
    private static final String FILE_TARGET_ATTRIBUTE = "data-vlx-file-target";

    /** Encodes a Java string as a quoted JSON string literal. */
    private static String json(String text) {
        StringBuilder out = new StringBuilder(text.length() + 8).append('"');
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '"' || c == '\\') out.append('\\').append(c);
            else if (c < 0x20) out.append(String.format("\\u%04x", (int) c));
            else out.append(c);
        }
        return out.append('"').toString();
    }
}
