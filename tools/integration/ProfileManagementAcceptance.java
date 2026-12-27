package io.vlinx.webview.integration;

import io.vlinx.webview.profile.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Verifies profile directory ownership and concurrent same-name creation races without launching a browser. */
public final class ProfileManagementAcceptance {
    private static int passed;
    private static void check(String name, boolean ok) {
        if (!ok) throw new AssertionError(name);
        passed++; System.out.println("PASS " + name);
    }
    private static boolean rejects(Runnable operation) {
        try { operation.run(); return false; } catch (IllegalArgumentException expected) { return true; }
    }
    public static void main(String[] args) throws Exception {
        Path work = Files.createTempDirectory("vlx-profile-management-");
        ExecutorService threads = Executors.newFixedThreadPool(2);
        try {
            Profiles first = Profiles.at(work.resolve("first"));
            Profiles other = Profiles.at(work.resolve("other"));
            Profile foreign = other.newProfile("foreign");
            Files.writeString(foreign.directory().resolve("sentinel"), "synthetic");
            check("cross-collection delete rejected and original profile preserved", rejects(() -> first.delete(foreign))
                    && Files.exists(foreign.directory().resolve("sentinel")));
            Files.createDirectories(work.resolve("first/external"));
            check("existing regular directory cannot be shadowed by incognito profile of same name", rejects(() -> first.newIncognitoProfile("external")));
            check("default profile name cannot be created as incognito", rejects(() -> first.newIncognitoProfile("default")));
            AtomicInteger success = new AtomicInteger();
            CyclicBarrier start = new CyclicBarrier(2);
            Callable<Void> create = () -> {
                start.await(3, TimeUnit.SECONDS);
                try { first.newProfile("race"); success.incrementAndGet(); }
                catch (IllegalArgumentException expected) { }
                return null;
            };
            Future<Void> a = threads.submit(create), b = threads.submit(create);
            a.get(5, TimeUnit.SECONDS); b.get(5, TimeUnit.SECONDS);
            check("only one concurrent same-name regular creation succeeds", success.get() == 1);
            success.set(0);
            CyclicBarrier incognitoStart = new CyclicBarrier(2);
            Callable<Void> createIncognito = () -> {
                incognitoStart.await(3, TimeUnit.SECONDS);
                try { first.newIncognitoProfile("incognito-race"); success.incrementAndGet(); }
                catch (IllegalArgumentException expected) { }
                return null;
            };
            a = threads.submit(createIncognito); b = threads.submit(createIncognito);
            a.get(5, TimeUnit.SECONDS); b.get(5, TimeUnit.SECONDS);
            check("only one concurrent same-name incognito creation succeeds", success.get() == 1);
            check("incognito profile does not create a profile directory", !Files.exists(work.resolve("first/incognito-race")));
            Profile valid = first.newProfile("delete-valid");
            first.delete(valid);
            check("regular deletion in owning collection removes directory and list entry", !Files.exists(valid.directory())
                    && first.list().stream().noneMatch(p -> p == valid));
            System.out.println("RESULT passed=" + passed + " failed=0");
        } finally {
            threads.shutdownNow(); threads.awaitTermination(3, TimeUnit.SECONDS);
            try (var paths = Files.walk(work)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }
}
