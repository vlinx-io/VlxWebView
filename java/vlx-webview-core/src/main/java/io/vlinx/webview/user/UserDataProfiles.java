package io.vlinx.webview.user;

import io.vlinx.webview.protocol.BodyWriter;
import io.vlinx.webview.protocol.HostChannel;
import io.vlinx.webview.protocol.MessageType;
import io.vlinx.webview.protocol.Results;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * Manages personal autofill profiles stored for web form completion, obtained via
 * {@code browser.userDataProfiles()}. Corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.user.UserDataProfiles}.
 *
 * <pre>{@code
 * Address address = Address.builder("US").city("San Francisco").streetAddress("1 Market St").build();
 * browser.userDataProfiles()
 *        .addAsync(UserDataProfile.builder(address).fullName("Jane Doe").email("jane@example.com").build())
 *        .join();
 * }</pre>
 *
 * <p><b>Form autofill must be enabled ({@code browser.autofillEnabled(true)}) for stored profiles
 * to appear as suggestions on web pages.</b> Disabling autofill keeps stored profiles intact while
 * suppressing suggestions in forms.
 */
public final class UserDataProfiles {

    private static final int OP_ALL = 0;
    private static final int OP_ADD = 1;
    private static final int OP_REMOVE = 2;
    private static final int OP_CLEAR = 3;

    private final HostChannel channel;

    public UserDataProfiles(HostChannel channel) {
        this.channel = channel;
    }

    private volatile java.util.function.BooleanSupplier forbidden = () -> false;

    /** Configures which threads are not allowed to block synchronously. <b>Internal use only</b>, set by {@code Browser}. */
    public void blockingGuard(java.util.function.BooleanSupplier guard) {
        this.forbidden = java.util.Objects.requireNonNull(guard, "guard");
    }

    private <T> T await(java.util.concurrent.CompletableFuture<T> future, String what) {
        return io.vlinx.webview.protocol.SyncWait.await(future, forbidden, what);
    }

    /**
     * Stores a profile and waits until it is visible in the engine's backing store. Corresponds to
     * JxBrowser's {@code add}.
     *
     * @throws NullPointerException if {@code profile} is null
     */
    public void add(UserDataProfile profile) {
        java.util.Objects.requireNonNull(profile, "profile");
        String guid = await(addAsync(profile), "save");
        // The engine assigns the GUID immediately and commits to backing storage asynchronously;
        // wait until it becomes readable so immediately subsequent read, remove, or clear calls observe it.
        settle(() -> guid.isEmpty() || await(allAsync(), "read").stream().anyMatch(x -> x.guid().equals(guid)));
    }

    /** Asynchronous counterpart of {@link #add}; completes with the GUID assigned by the engine. */
    public CompletableFuture<String> addAsync(UserDataProfile profile) {
        Map<String, String> record = new LinkedHashMap<>();
        record.put("country_code", profile.address().countryCode());
        put(record, "full_name", profile.fullName());
        put(record, "email", profile.email());
        put(record, "company_name", profile.companyName());
        put(record, "phone_number", profile.phoneNumber());
        put(record, "street_address", profile.address().streetAddress());
        put(record, "city", profile.address().city());
        put(record, "dependent_locality", profile.address().dependentLocality());
        put(record, "state", profile.address().state());
        put(record, "zip", profile.address().zip());
        BodyWriter writer = new BodyWriter().u8(OP_ADD);
        Results.writeRecord(writer, record);
        return channel.send(MessageType.AUTOFILL, writer.toBytes())
                .thenApply(Results::strings)
                .thenApply(values -> values.isEmpty() ? "" : values.get(0));
    }

    /** Returns all stored profiles, reading fresh from the engine on every call. */
    public List<UserDataProfile> all() {
        return await(allAsync(), "read");
    }

    public CompletableFuture<List<UserDataProfile>> allAsync() {
        return channel.send(MessageType.AUTOFILL, new BodyWriter().u8(OP_ALL).toBytes())
                .thenApply(Results::records)
                .thenApply(UserDataProfiles::toProfiles);
    }

    /**
     * Removes the given profile (identified by its GUID). Does nothing if the profile has not been stored.
     *
     * @throws NullPointerException if {@code profile} is null
     */
    public void remove(UserDataProfile profile) {
        java.util.Objects.requireNonNull(profile, "profile");
        String guid = profile.guid();
        await(remove(guid), "remove");
        settle(() -> await(allAsync(), "read").stream().noneMatch(x -> x.guid().equals(guid)));
    }

    /** Asynchronously removes a profile by GUID; completes with {@code false} if no matching GUID exists. */
    public CompletableFuture<Boolean> remove(String guid) {
        return channel.send(MessageType.AUTOFILL,
                        new BodyWriter().u8(OP_REMOVE).string(guid).toBytes())
                .thenApply(Results::bool);
    }

    /** Removes all stored profiles synchronously. */
    public void clear() {
        await(clearAsync(), "clear");
        settle(() -> await(allAsync(), "read").isEmpty());
    }

    /** Engine storage commits asynchronously: polls for up to 5 seconds until the mutation is visible. */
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

    private static List<UserDataProfile> toProfiles(List<Map<String, String>> records) {
        List<UserDataProfile> profiles = new ArrayList<>(records.size());
        for (Map<String, String> record : records) {
            Address address = new Address(
                    record.getOrDefault("street_address", ""),
                    record.getOrDefault("city", ""),
                    record.getOrDefault("dependent_locality", ""),
                    record.getOrDefault("state", ""),
                    record.getOrDefault("zip", ""),
                    record.getOrDefault("country_code", ""));
            profiles.add(new UserDataProfile(
                    record.getOrDefault("guid", ""),
                    record.getOrDefault("full_name", ""),
                    record.getOrDefault("email", ""),
                    record.getOrDefault("company_name", ""),
                    record.getOrDefault("phone_number", ""),
                    address));
        }
        return profiles;
    }

    private static void put(Map<String, String> record, String key, String value) {
        if (value != null && !value.isEmpty()) {
            record.put(key, value);
        }
    }
}
