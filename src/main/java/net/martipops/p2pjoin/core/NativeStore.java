package net.martipops.p2pjoin.core;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.UserPrincipal;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The helper executables, copied out of the jar into a private per-account directory and checked
 * against the SHA-256 the build baked into {@code natives/manifest.json}.
 *
 * <p>One layout everywhere: {@code <cache>/helpers/<sha16>/<file>}, one folder per helper version,
 * never deleted by the mod.
 * <ul>
 *   <li>Every path to it is walked one component at a time without following links before anything
 *       is resolved ({@link PrivateDir#ensure}): a junction or other reparse point anywhere is
 *       refused, and so is a symlink (on Linux/macOS a root-owned system symlink such as
 *       {@code /home -> var/home} is allowed, since only root can change it).</li>
 *   <li>Before <em>every</em> start the file is opened, and its owner, permissions and full
 *       SHA-256 are checked through that open file; the process is started while it is still
 *       held, with its own folder as the working directory.</li>
 *   <li>Linux/macOS: the folders are 0700 and ours, and every folder above is ours or root's and
 *       not writable by others. A copy that fails the checks is replaced.</li>
 *   <li>Windows: the account to trust is the JVM's own, looked up from the OS
 *       ({@link WinAcl#jvmPrincipal}). {@code p2pjoin}, {@code helpers}, the version folder and the
 *       file must be owned by it, with no other account allowed to write, add files, delete or
 *       change permissions. The file is held without write or delete sharing, so it and its
 *       folders can't change while it starts. A copy that fails the checks is refused (the
 *       message says which folder to delete), never deleted by name.</li>
 * </ul>
 * The jar's own bytes are checked against the manifest before they are written.
 */
public final class NativeStore {
    private static final Logger LOG = LoggerFactory.getLogger("p2pjoin");
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    private static final String MANIFEST = "natives/manifest.json";
    private static final int HASH_BUFFER = 64 * 1024;

    /** How executables are laid out and opened; see the class comment. */
    /**
     * @param me who the JVM runs as, taken from the OS before anything is created (Windows:
     *     {@link WinAcl#jvmPrincipal}); null means "the owner of a file we create", fine on POSIX
     *     where the folders were checked first.
     */
    public record Layout(Set<OpenOption> lockOptions, boolean windowsAcl, Principal me) {
        public static final Layout CACHED = new Layout(Set.of(), false, null);
    }

    @FunctionalInterface
    public interface Principal {
        UserPrincipal get() throws IOException;
    }

    /**
     * A verified executable, held open until {@link #close()}. Start the process before closing:
     * on Windows the open handle is what keeps the file and its folders from changing.
     */
    public record Verified(Path path, FileChannel held) implements AutoCloseable {
        static Verified unverified(Path path) {
            return new Verified(path, null);
        }

        @Override
        public void close() throws IOException {
            if (held != null) {
                held.close();
            }
        }
    }

    private final Path root;
    private final Function<String, InputStream> resources;
    private final String platform;
    private final Layout layout;

    /** @param resources opens a jar resource by path (no leading slash), or returns null. */
    public NativeStore(Path root, Function<String, InputStream> resources, String platform) {
        this(root, resources, platform, Layout.CACHED);
    }

    public NativeStore(Path root, Function<String, InputStream> resources, String platform, Layout layout) {
        this.root = root;
        this.resources = resources;
        this.platform = platform;
        this.layout = layout;
    }

    /** Dev runs read natives from a folder (the build's lenient staging); the release jar carries its own. */
    public static final String DEV_NATIVES_PROPERTY = "p2pjoin.nativesDir";

    public static NativeStore forThisJar() {
        Function<String, InputStream> res = name -> NativeStore.class.getResourceAsStream("/" + name);
        String dev = System.getProperty(DEV_NATIVES_PROPERTY);
        if (dev != null && !dev.isBlank()) {
            Path base = Path.of(dev);
            res = name -> {
                try {
                    return Files.newInputStream(base.resolve(name.substring("natives/".length())));
                } catch (IOException e) {
                    return null;
                }
            };
        }
        String p = platform();
        Layout layout = p.startsWith("windows-") ? new Layout(Set.of(), true, WinAcl::jvmPrincipal) : Layout.CACHED;
        return new NativeStore(PrivateDir.defaultCacheRoot().resolve("helpers"), res, p, layout);
    }

    /** Platform folder name inside the jar, matching scripts/build-helpers.sh. */
    public static String platform() {
        String os = System.getProperty("os.name").toLowerCase(Locale.ROOT);
        String arch = System.getProperty("os.arch").toLowerCase(Locale.ROOT);
        String a = (arch.equals("aarch64") || arch.equals("arm64")) ? "aarch64" : "x86_64";
        String o = os.contains("win") ? "windows" : (os.contains("mac") || os.contains("darwin")) ? "macos" : "linux";
        return o + "-" + a;
    }

    record Entry(String file, String sha256, long size) {}

    Entry manifestEntry() throws IOException {
        JsonObject manifest;
        try (InputStream in = resources.apply(MANIFEST)) {
            if (in == null) {
                throw new IOException("this build has no " + MANIFEST);
            }
            manifest = JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (RuntimeException e) {
            throw new IOException("unreadable " + MANIFEST, e);
        }
        JsonObject platforms = manifest.getAsJsonObject("platforms");
        if (platforms == null || !platforms.has(platform)) {
            throw new IOException("this build has no helper for " + platform);
        }
        JsonObject e = platforms.getAsJsonObject(platform);
        String file = e.get("file").getAsString();
        String sha = e.get("sha256").getAsString();
        long size = e.get("size").getAsLong();
        if (!file.equals("p2pjoin-helper") && !file.equals("p2pjoin-helper.exe")) {
            throw new IOException("bad helper file name in the manifest");
        }
        if (!SHA256.matcher(sha).matches() || size <= 0) {
            throw new IOException("bad helper entry in the manifest");
        }
        return new Entry(file, sha, size);
    }

    /**
     * A verified executable to start, held open. Call right before each start, and start the
     * process before closing it.
     */
    public Verified verifiedExecutable() throws IOException {
        Entry entry = manifestEntry();
        return cached(entry);
    }

    private Verified cached(Entry entry) throws IOException {
        // Windows: the account to trust, from the OS, before anything is created or checked.
        UserPrincipal me = layout.me() != null ? layout.me().get() : null;
        // Secure the store root itself first (refuses links and junctions on the way, and a foreign
        // root; tightens ours), then the per-version folder inside it.
        Path realRoot = PrivateDir.ensure(root, !layout.windowsAcl());
        Path dir = PrivateDir.ensure(realRoot.resolve(entry.sha256().substring(0, 16)), !layout.windowsAcl());
        if (me == null) {
            me = PrivateDir.currentUser(dir);
        }
        if (layout.windowsAcl()) {
            requireOwnedAndPrivate(me, dir, realRoot, realRoot.getParent());
        }
        Path exe = dir.resolve(entry.file());
        Verified v = openIfTrusted(dir, exe, entry, me);
        if (v != null) {
            return v;
        }
        if (Files.exists(exe, LinkOption.NOFOLLOW_LINKS)) {
            if (layout.windowsAcl()) {
                throw new IOException("the helper at " + exe + " failed its checks; not running it. Close Minecraft, delete "
                        + dir + " and start again");
            }
            Files.delete(exe); // POSIX: the folder and every one above are ours alone (checked above)
        }
        byte[] bytes = jarBytes(entry);
        Path tmp = layout.windowsAcl()
                ? Files.createTempFile(dir, entry.file(), ".partial", WinAcl.attribute(WinAcl.ownerOnly(me, false)))
                : Files.createTempFile(dir, entry.file(), ".partial");
        try {
            try (FileChannel ch = FileChannel.open(tmp, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS)) {
                ch.write(ByteBuffer.wrap(bytes));
                ch.force(true);
            }
            if (Files.getFileStore(tmp).supportsFileAttributeView("posix")) {
                Files.setPosixFilePermissions(tmp, EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_EXECUTE));
            }
            try {
                Files.move(tmp, exe, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException raced) {
                // Another start put its copy in place first (Windows can't replace a running one).
                // Whatever is there now gets the full check below.
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
        v = openIfTrusted(dir, exe, entry, me);
        if (v == null) {
            throw new IOException("the helper changed while it was being written: " + exe);
        }
        return v;
    }

    /** Windows: each folder is a plain folder owned by {@code me} that nobody else may change. */
    private static void requireOwnedAndPrivate(UserPrincipal me, Path... dirs) throws IOException {
        for (Path p : dirs) {
            BasicFileAttributes a = Files.readAttributes(p, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!a.isDirectory() || a.isSymbolicLink() || a.isOther()) {
                throw new IOException(p + " is a link or junction; refusing to use it");
            }
            UserPrincipal owner = Files.getOwner(p, LinkOption.NOFOLLOW_LINKS);
            if (!owner.equals(me)) {
                throw new IOException(p + " is owned by " + owner.getName() + ", not " + me.getName());
            }
            WinAcl.requireOwnerOnly(p, me);
        }
    }

    /**
     * Open {@code exe} (with the layout's lock options) and, through that handle, check it: a
     * regular file, not a link, owned by us, nobody else may change it or its folder, the
     * manifest's size and SHA-256. The open handle is returned; null if any check fails.
     */
    private Verified openIfTrusted(Path dir, Path exe, Entry entry, UserPrincipal me) throws IOException {
        if (!Files.isRegularFile(exe, LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        Set<OpenOption> opts = new HashSet<>();
        opts.add(StandardOpenOption.READ);
        opts.add(LinkOption.NOFOLLOW_LINKS);
        if (layout.windowsAcl()) {
            opts.addAll(WinAcl.lockAgainstChange());
        } else if (layout.lockOptions() != null) {
            opts.addAll(layout.lockOptions());
        }
        FileChannel ch;
        try {
            ch = FileChannel.open(exe, opts);
        } catch (IOException e) {
            return null;
        }
        boolean ok = false;
        try {
            // From here the path is pinned (Windows: by the lock; elsewhere: by the private ancestry).
            if (!Files.isRegularFile(exe, LinkOption.NOFOLLOW_LINKS)) {
                return null;
            }
            // Both owned by the JVM's account (not just by the same account as each other).
            if (!Files.getOwner(exe, LinkOption.NOFOLLOW_LINKS).equals(me) || !Files.getOwner(dir, LinkOption.NOFOLLOW_LINKS).equals(me)) {
                return null;
            }
            if (layout.windowsAcl()) {
                try {
                    WinAcl.requireOwnerOnly(dir, me);
                    WinAcl.requireOwnerOnly(exe, me);
                } catch (IOException e) {
                    LOG.warn("Not running the helper: {}", LogSafe.text(e.getMessage()));
                    return null;
                }
            } else if (Files.getFileStore(exe).supportsFileAttributeView("posix")) {
                Set<PosixFilePermission> p = Files.getPosixFilePermissions(exe, LinkOption.NOFOLLOW_LINKS);
                if (p.contains(PosixFilePermission.GROUP_WRITE) || p.contains(PosixFilePermission.OTHERS_WRITE)) {
                    return null;
                }
            }
            if (ch.size() != entry.size() || !sha256(ch).equals(entry.sha256())) {
                return null;
            }
            ok = true;
            return new Verified(exe, ch);
        } finally {
            if (!ok) {
                ch.close();
            }
        }
    }

    private static String sha256(FileChannel ch) throws IOException {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            ByteBuffer buf = ByteBuffer.allocate(HASH_BUFFER);
            long pos = 0;
            int n;
            while ((n = ch.read(buf, pos)) > 0) {
                buf.flip();
                md.update(buf);
                buf.clear();
                pos += n;
            }
            return HexFormat.of().formatHex(md.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private byte[] jarBytes(Entry entry) throws IOException {
        String name = "natives/" + platform + "/" + entry.file();
        byte[] bytes;
        try (InputStream in = resources.apply(name)) {
            if (in == null) {
                throw new IOException("this build has no " + name);
            }
            bytes = in.readAllBytes();
        }
        if (bytes.length != entry.size() || !sha256(bytes).equals(entry.sha256())) {
            throw new IOException("the helper inside the jar does not match its manifest; the jar is damaged");
        }
        return bytes;
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

}
