package io.vlinx.webview.protocol;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.io.IOException;
import java.util.concurrent.CompletionException;

/**
 * Decoders for three shared response shapes: boolean, string list, and record list.
 *
 * <p>Features such as spellcheck, autofill, and extensions return similarly structured values and
 * share these encodings instead of defining per-feature wire formats. Record values are always
 * encoded as strings and converted to integers or booleans by callers by field name, allowing the
 * host to add fields without breaking wire compatibility.
 */
public final class Results {

    private Results() {
    }

    /** Decodes a single boolean result, throwing if the response type does not match. */
    public static boolean bool(Message message) {
        expect(message, MessageType.BOOL_RESULT);
        return new BodyReader(message.body()).u8() != 0;
    }

    /** Decodes a list of strings. */
    public static List<String> strings(Message message) {
        expect(message, MessageType.STRINGS_RESULT);
        BodyReader reader = new BodyReader(message.body());
        int count = reader.i32();
        List<String> values = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            values.add(reader.string());
        }
        return values;
    }

    /** Decodes a list of ordered string key-value records without checking the message type (for event payloads using record encoding). */
    public static List<Map<String, String>> recordsOf(Message message) {
        return readRecords(message.reader());
    }

    /** Decodes a {@link MessageType#RECORDS_RESULT} response as a list of ordered string key-value records. */
    public static List<Map<String, String>> records(Message message) {
        expect(message, MessageType.RECORDS_RESULT);
        return readRecords(new BodyReader(message.body()));
    }

    private static List<Map<String, String>> readRecords(BodyReader reader) {
        int count = reader.i32();
        List<Map<String, String>> records = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int fields = reader.i32();
            Map<String, String> record = new LinkedHashMap<>();
            for (int f = 0; f < fields; f++) {
                record.put(reader.string(), reader.string());
            }
            records.add(record);
        }
        return records;
    }

    /** Encodes a string key-value map into {@code writer}, matching the format decoded by {@link #records}. */
    public static BodyWriter writeRecord(BodyWriter writer, Map<String, String> record) {
        writer.i32(record.size());
        for (Map.Entry<String, String> entry : record.entrySet()) {
            writer.string(entry.getKey());
            writer.string(entry.getValue());
        }
        return writer;
    }

    /** Verifies that the operation succeeded, throwing if the host returned {@link MessageType#ERROR}. */
    public static void ok(Message message) {
        rejectError(message);
    }

    private static void expect(Message message, int type) {
        rejectError(message);
        if (message.type() != type) {
            // Indicates a genuine protocol mismatch between Java and host opcodes or field layout.
            throw new CompletionException(new ProtocolException(
                    "Unexpected response type: expected 0x" + Integer.toHexString(type)
                            + ", got 0x" + Integer.toHexString(message.type())));
        }
    }

    // The host explicitly reported an operation failure; surface it as IOException rather than ProtocolException.
    private static void rejectError(Message message) {
        if (message.type() == MessageType.ERROR) {
            throw new CompletionException(
                    new IOException("Host error: " + new BodyReader(message.body()).string()));
        }
    }
}
