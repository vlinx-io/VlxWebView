package io.vlinx.webview.profile;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * Manages user profiles: creation, listing, and deletion. Profiles are organized by name under a
 * single root directory, each in its own subdirectory.
 *
 * <pre>{@code
 * Profiles profiles = Profiles.at(Path.of(System.getProperty("user.home"), ".vlx-webview", "profiles"));
 * Profile work = profiles.newProfile("work");
 * Browser browser = Browser.launch(BrowserOptions.builder().profile(work).build());
 * }</pre>
 *
 * <p>Two sources are supported: {@link io.vlinx.webview.Engine#profiles()} is bound to an engine
 * (like JxBrowser, allowing multiple browsers to share a profile concurrently); {@link #at(Path)}
 * provides a directory-backed collection for standalone {@code Browser.launch} instances (one
 * process per instance, so each persistent profile can be used by only one instance at a time).
 */
public final class Profiles implements io.vlinx.webview.engine.EngineService {

    /** Returns the engine owning this profile collection, or {@code null} for {@link #at(Path)}. */
    @Override
    public io.vlinx.webview.Engine engine() {
        return backend == null ? null : backend.engine();
    }

    /**
     * Engine-side operations backing a profile collection. <b>For internal use</b>, implemented by
     * {@link io.vlinx.webview.Engine}.
     */
    public interface Backend {
        /** Returns the engine owning this profile collection. */
        io.vlinx.webview.Engine engine();

        /** Asks the engine to create a profile for {@code directory} ({@code null} for incognito), returning its engine profile ID. */
        int newProfile(Path directory);

        /**
         * Asks the engine to release this profile (an ID below 1 means it was never created in the
         * engine). Chromium destroys loaded profiles only upon process exit and may flush files on
         * shutdown, so the directory is cleaned up again after the engine exits.
         */
        void deleteProfile(Profile profile, int id);

        /** Opens a browser inside the engine using this profile. */
        io.vlinx.webview.Browser newBrowser(Profile profile);

        /** Returns the cookie store for this profile without requiring an open browser. */
        io.vlinx.webview.net.CookieStore cookieStore(Profile profile);

        /** Returns stored address profiles (autofill) for this profile without requiring an open browser. */
        io.vlinx.webview.user.UserDataProfiles userDataProfiles(Profile profile);

        /** Returns extensions for this profile without requiring an open browser. */
        io.vlinx.webview.extensions.Extensions extensions(Profile profile);

        /** Returns the plugins service for this profile without requiring an open browser. */
        io.vlinx.webview.plugin.Plugins plugins(Profile profile);

        /** Returns stored credit cards (autofill) for this profile without requiring an open browser. */
        io.vlinx.webview.card.CreditCards creditCards(Profile profile);

        /** Returns the password store for this profile. */
        io.vlinx.webview.password.PasswordStore passwordStore(Profile profile);

        /** Returns the network service for this profile: cookies and proxy work without an open browser; callbacks and events cover current and future browsers on the profile. */
        io.vlinx.webview.net.Network network(Profile profile);

        /** Returns downloads across all browsers opened on this profile during the current session. */
        io.vlinx.webview.download.Downloads downloads(Profile profile);

        /** Returns zoom levels applying to all current and future browsers on this profile. */
        io.vlinx.webview.zoom.ZoomLevels zoomLevels(Profile profile);

        /** Returns permission callbacks applying to all current and future browsers on this profile. */
        io.vlinx.webview.permission.Permissions permissions(Profile profile);

        /** Returns proxy settings for this profile without requiring an open browser. */
        io.vlinx.webview.net.proxy.Proxy proxy(Profile profile);

        /** Returns the HTTP cache for this profile without requiring an open browser. */
        io.vlinx.webview.cache.HttpCache httpCache(Profile profile);

        /** Returns the HTTP authentication cache for this profile without requiring an open browser. */
        io.vlinx.webview.cache.HttpAuthCache httpAuthCache(Profile profile);
    }

    static final String DEFAULT_NAME = "default";

    private static final Map<Path, Profiles> INSTANCES = new ConcurrentHashMap<>();

    private final Path root;
    private final Path defaultDirectory;
    private final Backend backend;
    /** Directory name prefix prepended to profile names so engine profiles can coexist alongside Chromium's own subdirectories. */
    private final String prefix;
    /** Deleted profile names whose directories could not yet be fully removed (e.g., locked on Windows until the engine exits). */
    private final java.util.Set<String> deleted = new java.util.HashSet<>();
    private final Map<String, Profile> profiles = new ConcurrentHashMap<>();

    private Profiles(Path root) {
        this(root, root.resolve(DEFAULT_NAME), null, "");
    }

    private Profiles(Path root, Path defaultDirectory, Backend backend, String prefix) {
        this.root = root;
        this.defaultDirectory = defaultDirectory;
        this.backend = backend;
        this.prefix = prefix;
    }

    /**
     * Creates an engine-backed profile collection. <b>For internal use</b> by {@link io.vlinx.webview.Engine}.
     *
     * <p>Chromium only accepts profile directories directly under the user data root (deeper paths
     * fail and fall back to in-memory profiles), so named profiles sit alongside the default
     * profile and Chromium's own directories under {@code prefix + name}.
     *
     * @param dataDirectory the engine's user data directory, which also serves as the default profile directory
     * @param prefix        directory name prefix for named profiles
     */
    public static Profiles forEngine(Path dataDirectory, String prefix, Backend backend) {
        Path data = dataDirectory.toAbsolutePath().normalize();
        return new Profiles(data, data, Objects.requireNonNull(backend, "backend"), Objects.requireNonNull(prefix, "prefix"));
    }

    /** Returns the profile collection rooted at {@code root} (one shared instance per normalized root path). */
    public static Profiles at(Path root) {
        return INSTANCES.computeIfAbsent(root.toAbsolutePath().normalize(), Profiles::new);
    }

    /** Lists all profiles under the root directory with the default profile first, regardless of whether any browser instance is currently using them. */
    public synchronized List<Profile> list() {
        List<Profile> out = new ArrayList<>();
        out.add(defaultProfile());
        deleted.removeIf(name -> !Files.exists(root.resolve(prefix + name)));
        if (Files.isDirectory(root)) {
            try (Stream<Path> children = Files.list(root)) {
                children.filter(Files::isDirectory)
                        .map(dir -> dir.getFileName().toString())
                        .filter(name -> name.startsWith(prefix) && name.length() > prefix.length())
                        .map(name -> name.substring(prefix.length()))
                        .filter(name -> !DEFAULT_NAME.equals(name) && !deleted.contains(name))
                        .sorted(Comparator.naturalOrder())
                        .forEach(name -> out.add(profileOf(name)));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        for (Profile profile : profiles.values()) {
            if (profile.isIncognito() && !out.contains(profile)) {
                out.add(profile);
            }
        }
        return List.copyOf(out);
    }

    /** Returns the default profile: {@code default} under the root for {@link #at(Path)}, or the engine's data directory for engine profiles. */
    public Profile defaultProfile() {
        return profileOf(DEFAULT_NAME);
    }

    /**
     * Creates a new persistent profile. The name may contain Unicode letters, digits, underscores,
     * and hyphens, and is used for the directory name.
     *
     * @throws IllegalArgumentException if the name is invalid or already exists
     */
    public synchronized Profile newProfile(String name) {
        checkName(name);
        if (profiles.containsKey(name) || Files.exists(root.resolve(prefix + name))) {
            throw new IllegalArgumentException("A profile named '" + name + "' already exists");
        }
        try {
            Files.createDirectories(root);
            Files.createDirectory(root.resolve(prefix + name));
        } catch (FileAlreadyExistsException e) {
            throw new IllegalArgumentException("A profile named '" + name + "' already exists", e);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        Profile profile = profileOf(name);
        if (backend != null) profile.hostId(backend.newProfile(profile.directory()));
        return profile;
    }

    /** Creates a new incognito profile that writes nothing to disk and disappears when closed. */
    public synchronized Profile newIncognitoProfile(String name) {
        checkName(name);
        if (DEFAULT_NAME.equals(name) || profiles.containsKey(name) || Files.exists(root.resolve(prefix + name))) {
            throw new IllegalArgumentException("A profile named '" + name + "' already exists");
        }
        Profile profile = new Profile(this, name, null, true);
        if (backend != null) profile.hostId(backend.newProfile(null));
        profiles.put(name, profile);
        return profile;
    }

    /**
     * Deletes a profile along with its directory. Neither the default profile nor a profile
     * currently in use by any browser instance can be deleted.
     *
     * @throws IllegalArgumentException if {@code profile} does not belong to this collection or is an engine's default profile ({@code The default profile cannot be deleted.})
     * @throws IllegalStateException    if {@code profile} is currently in use or is the default profile of {@link #at(Path)}
     */
    public synchronized void delete(Profile profile) {
        Objects.requireNonNull(profile, "profile");
        if (profile.owner() != this) {
            throw new IllegalArgumentException("Profile does not belong to this Profiles collection");
        }
        if (profile.isDefault()) {
            if (backend != null) throw new IllegalArgumentException("The default profile cannot be deleted.");
            throw new IllegalStateException("The default profile cannot be deleted.");
        }
        if (!profile.browsers().isEmpty()) {
            throw new IllegalStateException("Profile '" + profile.name() + "' is still in use by active browser instances; close them first");
        }
        if (backend != null) {
            backend.deleteProfile(profile, profile.hostIdIfCreated());
        }
        profiles.remove(profile.name());
        if (profile.directory() != null) {
            deleteTree(profile.directory());
            // On Windows, locked files may remain until engine shutdown (see deleteTree); exclude from list() meanwhile.
            if (Files.exists(profile.directory())) deleted.add(profile.name());
        }
    }

    /**
     * Recursively deletes a profile directory. Because the engine may flush cache or preference
     * files briefly after releasing a profile, deletion retries when newly written files appear and
     * ignores files that have already disappeared.
     *
     * <p>On Windows, open files cannot be unlinked while Chromium keeps a loaded profile's files
     * open for the lifetime of the engine process; leftover files are tolerated here and cleaned up
     * when the engine shuts down (see {@code Engine.deletedProfileDirectories}).
     */
    private static void deleteTree(Path directory) {
        IOException last = null;
        for (int attempt = 0; attempt < 20 && Files.exists(directory); attempt++) {
            try (Stream<Path> tree = Files.walk(directory)) {
                for (Path path : tree.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(path);
                }
                return;
            } catch (java.nio.file.FileSystemException e) {
                // Non-empty directory (new file flushed), file vanished, or file still locked on Windows: retry.
                last = e;
            } catch (UncheckedIOException e) {
                last = e.getCause();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        if (Files.exists(directory) && !System.getProperty("os.name", "").startsWith("Windows")) {
            throw new UncheckedIOException(last != null ? last : new IOException("Failed to delete profile directory: " + directory));
        }
    }

    private Profile profileOf(String name) {
        return profiles.computeIfAbsent(name, key -> {
            boolean isDefault = DEFAULT_NAME.equals(key);
            Profile profile = new Profile(this, key, isDefault ? defaultDirectory : root.resolve(prefix + key), false);
            // The engine's default profile is its global request context (ID 0); existing named directories are created in the engine lazily when first used.
            if (backend != null && isDefault) profile.hostId(0);
            return profile;
        });
    }

    Backend backend() {
        return backend;
    }

    /** Returns whether {@code profile} is still present in this collection (false once deleted). */
    boolean contains(Profile profile) {
        return profiles.get(profile.name()) == profile;
    }

    private static void checkName(String name) {
        if (name == null || name.isBlank() || !name.matches("[\\p{L}\\p{N}_\\-]+")) {
            throw new IllegalArgumentException("Profile name may contain only letters, digits, underscores, and hyphens: " + name);
        }
    }
}
