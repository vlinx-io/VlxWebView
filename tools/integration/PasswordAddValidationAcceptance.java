import io.vlinx.webview.password.PasswordStore;
import io.vlinx.webview.protocol.*;
import java.util.*;
import java.util.concurrent.*;

/** Verifies public parameter boundaries and existing wire protocol only; does not launch a browser or access profile storage. */
public final class PasswordAddValidationAcceptance {
    private static int checks;
    private static final class Host implements HostChannel {
        final List<Message> sent = new ArrayList<>();
        CompletableFuture<Message> next = response(true);
        @Override public CompletableFuture<Message> send(int type, byte[] body) {
            sent.add(new Message(type, sent.size() + 1, body));
            return next;
        }
    }
    private static CompletableFuture<Message> response(boolean value) {
        return CompletableFuture.completedFuture(new Message(MessageType.BOOL_RESULT, 1,
                new BodyWriter().u8(value ? 1 : 0).toBytes()));
    }
    private static Map<String, String> record(Message message) {
        if (message.type() != MessageType.AUTOFILL) throw new AssertionError("Unexpected request type");
        BodyReader reader = message.reader();
        if (reader.u8() != 9) throw new AssertionError("Unexpected opcode");
        int size = reader.i32();
        Map<String, String> fields = new LinkedHashMap<>();
        for (int i = 0; i < size; i++) fields.put(reader.string(), reader.string());
        if (reader.remaining() != 0) throw new AssertionError("Unexpected trailing fields");
        return fields;
    }
    private static void check(String label, boolean result) {
        if (!result) throw new AssertionError(label);
        checks++;
        System.out.println("PASS " + label);
    }
    public static void main(String[] args) throws Exception {
        Host host = new Host();
        PasswordStore store = new PasswordStore(host);
        boolean rejected = false;
        try { store.add("https://synthetic.invalid/login", "Synthetic", ""); }
        catch (IllegalArgumentException expected) { rejected = true; }
        check("saved empty password rejected synchronously", rejected);
        check("invalid saved record sends no request", host.sent.isEmpty());
        boolean blocked = store.addNeverSaved("https://synthetic.invalid/login").get(2, TimeUnit.SECONDS);
        Map<String, String> blockedFields = record(host.sent.get(0));
        check("blocked empty password retains original record", blocked && blockedFields.equals(Map.of(
                "url", "https://synthetic.invalid/login", "login", "", "password", "", "blocked", "true")));
        boolean saved = store.add("https://synthetic.invalid/login", "Synthetic", "Synthetic-secret").get(2, TimeUnit.SECONDS);
        check("saved nonempty record retains original fields", saved && record(host.sent.get(1)).equals(Map.of(
                "url", "https://synthetic.invalid/login", "login", "Synthetic", "password", "Synthetic-secret", "blocked", "false")));
        boolean whitespace = store.add("https://synthetic.invalid/login", "Synthetic", " ").get(2, TimeUnit.SECONDS);
        check("whitespace password retains existing send behavior", whitespace && " ".equals(record(host.sent.get(2)).get("password")));
        host.next = response(false);
        check("backend false remains false", !store.add("https://synthetic.invalid/login", "Synthetic", "Synthetic-secret").get(2, TimeUnit.SECONDS));
        IllegalStateException failure = new IllegalStateException("Synthetic backend failure");
        host.next = CompletableFuture.failedFuture(failure);
        boolean originalFailure = false;
        try { store.add("https://synthetic.invalid/login", "Synthetic", "Synthetic-secret").get(2, TimeUnit.SECONDS); }
        catch (ExecutionException expected) { originalFailure = expected.getCause() == failure; }
        check("backend future failure preserves original cause", originalFailure);
        System.out.println("CHECKS=" + checks + " FAILURES=0");
    }
}
