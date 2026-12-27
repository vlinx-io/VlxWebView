package io.vlinx.webview.card;

import io.vlinx.webview.protocol.BodyWriter;
import io.vlinx.webview.protocol.HostChannel;
import io.vlinx.webview.protocol.MessageType;
import io.vlinx.webview.protocol.Results;

import java.time.Month;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * Manages locally stored autofill credit cards, accessed via {@code browser.creditCards()}.
 * Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.card.CreditCards}.
 *
 * <pre>{@code
 * browser.creditCards()
 *        .add(CreditCard.builder("4111111111111111", YearMonth.of(2030, 6))
 *                       .cardholder("JANE DOE").build());
 * }</pre>
 *
 * <p>Manages local autofill cards only; cloud-synced Google account cards do not expose full card
 * numbers and are not listed here.
 */
public final class CreditCards {

    private static final int OP_ALL = 4;
    private static final int OP_ADD = 5;
    private static final int OP_REMOVE = 6;
    private static final int OP_CLEAR = 7;

    private final HostChannel channel;

    public CreditCards(HostChannel channel) {
        this.channel = channel;
    }

    private volatile java.util.function.BooleanSupplier forbidden = () -> false;

    /** Configures which threads forbid synchronous blocking waits. For internal use by {@code Browser}. */
    public void blockingGuard(java.util.function.BooleanSupplier guard) {
        this.forbidden = java.util.Objects.requireNonNull(guard, "guard");
    }

    private <T> T await(java.util.concurrent.CompletableFuture<T> future, String what) {
        return io.vlinx.webview.protocol.SyncWait.await(future, forbidden, what);
    }

    /**
     * Stores a credit card and waits until it becomes visible in the engine's backing store.
     * Corresponds to JxBrowser's {@code add}.
     *
     * @throws NullPointerException if {@code card} is {@code null}
     */
    public void add(CreditCard card) {
        java.util.Objects.requireNonNull(card, "card");
        String guid = await(addAsync(card), "save credit card");
        // The engine returns the GUID before flushing asynchronously to storage; wait until visible
        // so immediate subsequent reads, removals, or clears observe the new record.
        settle(() -> guid.isEmpty() || await(allAsync(), "read credit cards").stream().anyMatch(x -> x.guid().equals(guid)));
    }

    /** Asynchronous counterpart of {@link #add}, resolving to the engine-assigned GUID. */
    public CompletableFuture<String> addAsync(CreditCard card) {
        Map<String, String> record = new LinkedHashMap<>();
        if (!card.cardholder().isEmpty()) {
            record.put("cardholder", card.cardholder());
        }
        record.put("number", card.number());
        record.put("expiration_month", String.valueOf(card.expirationMonth().getValue()));
        record.put("expiration_year", String.valueOf(card.expirationYear()));
        BodyWriter writer = new BodyWriter().u8(OP_ADD);
        Results.writeRecord(writer, record);
        return channel.send(MessageType.AUTOFILL, writer.toBytes())
                .thenApply(Results::strings)
                .thenApply(values -> values.isEmpty() ? "" : values.get(0));
    }

    /** Returns all locally stored credit cards, reading fresh state from the engine on each call. */
    public List<CreditCard> all() {
        return await(allAsync(), "read credit cards");
    }

    public CompletableFuture<List<CreditCard>> allAsync() {
        return channel.send(MessageType.AUTOFILL, new BodyWriter().u8(OP_ALL).toBytes())
                .thenApply(Results::records)
                .thenApply(CreditCards::toCards);
    }

    /**
     * Removes the given credit card (matched by GUID). Does nothing if the card is not stored.
     *
     * @throws NullPointerException if {@code card} is {@code null}
     */
    public void remove(CreditCard card) {
        java.util.Objects.requireNonNull(card, "card");
        String guid = card.guid();
        await(remove(guid), "remove credit card");
        settle(() -> await(allAsync(), "read credit cards").stream().noneMatch(x -> x.guid().equals(guid)));
    }

    /** Removes a credit card by GUID asynchronously. */
    public CompletableFuture<Boolean> remove(String guid) {
        return channel.send(MessageType.AUTOFILL,
                        new BodyWriter().u8(OP_REMOVE).string(guid).toBytes())
                .thenApply(Results::bool);
    }

    /** Removes all stored credit cards and waits until storage reflects the change. */
    public void clear() {
        await(clearAsync(), "clear credit cards");
        settle(() -> await(allAsync(), "read credit cards").isEmpty());
    }

    /** Polls up to 5 seconds until an asynchronous engine storage update becomes visible. */
    private void settle(java.util.function.BooleanSupplier visible) {
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
        while (!visible.getAsBoolean()) {
            if (System.nanoTime() > deadline) return;
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    public CompletableFuture<Void> clearAsync() {
        return channel.send(MessageType.AUTOFILL, new BodyWriter().u8(OP_CLEAR).toBytes())
                .thenAccept(Results::ok);
    }

    private static List<CreditCard> toCards(List<Map<String, String>> records) {
        List<CreditCard> cards = new ArrayList<>(records.size());
        for (Map<String, String> record : records) {
            int month = parse(record.get("expiration_month"), 1);
            int year = parse(record.get("expiration_year"), 1970);
            cards.add(new CreditCard(
                    record.getOrDefault("guid", ""),
                    record.getOrDefault("cardholder", ""),
                    record.getOrDefault("number", ""),
                    Month.of(Math.max(1, Math.min(12, month))),
                    year,
                    CreditCardNetwork.fromIdentifier(record.get("network"))));
        }
        return cards;
    }

    private static int parse(String value, int fallback) {
        if (value == null || value.isEmpty()) {
            return fallback;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }
}
