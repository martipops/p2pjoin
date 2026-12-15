package net.martipops.p2pjoin.core;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;

/**
 * Directories only this account can change.
 *
 * <p>On POSIX: each directory we create is 0700, must be a real directory (not a symlink) owned by
 * us, and every ancestor up to the root must be owned by us or root and not writable by group or
 * others (unless sticky, like /tmp). With that, no other account can replace anything inside
 * between our check and our use. On Windows the ACL is set to the owner only, inherited by children;
 * Windows ancestors are not checked here, so the helper does not rely on these folders there (see
 * {@link NativeStore}), and hosting is refused on Windows.
 */
public final class PrivateDir {
    private static final int SYSTEM_UID = 0;
    private static final int GROUP_OTHER_WRITE = 0022;
    private static final int STICKY = 01000;
    private static final boolean POSIX = FileSystems.getDefault().supportedFileAttributeViews().contains("posix");
    private static final boolean UNIX_VIEW = FileSystems.getDefault().supportedFileAttributeViews().contains("unix");

    private PrivateDir() {}

    /** The per-account cache root for this OS ({@code .../p2pjoin}), not inside the game folder. */
    public static Path defaultCacheRoot() {
        String os = System.getProperty("os.name").toLowerCase(Locale.ROOT);
        Path home = Path.of(System.getProperty("user.home"));
        if (os.contains("win")) {
            String local = System.getenv("LOCALAPPDATA");
            return (local != null && !local.isBlank() ? Path.of(local) : home.resolve("AppData").resolve("Local")).resolve("p2pjoin");
        }
        if (os.contains("mac") || os.contains("darwin")) {
            return home.resolve("Library").resolve("Caches").resolve("p2pjoin");
        }
        String xdg = System.getenv("XDG_CACHE_HOME");
        Path base = xdg != null && Path.of(xdg).isAbsolute() ? Path.of(xdg) : home.resolve(".cache");
        return base.resolve("p2pjoin");
    }

    /**
     * Create {@code dir} (and missing parents) privately, then check it and its whole ancestry.
     * Returns the real path, which callers must use from then on.
     */
    public static Path ensure(Path dir, boolean checkAncestors) throws IOException {
        Path abs = dir.toAbsolutePath().normalize();
        // Before anything is created or resolved: walk the path as written, one component at a
        // time, never following a link, and refuse links and junctions on the way.
        refuseLinks(abs);
        createPrivately(abs);
        refuseLinks(abs); // and what we just created
        if (Files.isSymbolicLink(abs)) {
            throw new IOException(abs + " is a symlink; refusing to use it");
        }
        Path real = abs.toRealPath();
        UserPrincipal me = currentUser(real);
        checkOwnAndPrivate(real, me);
        if (checkAncestors && POSIX) {
            for (Path p = real.getParent(); p != null; p = p.getParent()) {
                checkAncestor(p, me);
            }
        }
        return real;
    }

    /**
     * Walk {@code abs} from its root without following links. A junction or any other reparse
     * point (Java: "other") is refused. A symlink is refused too, except on Linux/macOS one owned by
     * root inside a root-owned folder that nobody else can write (like {@code /home -> var/home} on
     * Fedora Atomic): only root can change those. Components that don't exist yet are left to
     * {@link #createPrivately}.
     */
    static void refuseLinks(Path abs) throws IOException {
        Path p = abs.getRoot();
        for (Path name : abs) {
            Path parent = p;
            p = p == null ? name : p.resolve(name);
            BasicFileAttributes a;
            try {
                a = Files.readAttributes(p, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            } catch (java.nio.file.NoSuchFileException missing) {
                return;
            }
            if (a.isOther()) {
                throw new IOException(p + " is a junction or other reparse point; refusing to use a path through it");
            }
            if (a.isSymbolicLink() && !rootOwnedSystemLink(p, parent)) {
                throw new IOException(p + " is a symlink; refusing to use a path through it (use the real folder)");
            }
        }
    }

    /** A symlink only root could have made or can change: root's, in a root-owned folder others can't write. */
    private static boolean rootOwnedSystemLink(Path link, Path parent) throws IOException {
        if (!UNIX_VIEW || parent == null) {
            return false;
        }
        int linkUid = (Integer) Files.getAttribute(link, "unix:uid", LinkOption.NOFOLLOW_LINKS);
        int parentUid = (Integer) Files.getAttribute(parent, "unix:uid", LinkOption.NOFOLLOW_LINKS);
        int parentMode = (Integer) Files.getAttribute(parent, "unix:mode", LinkOption.NOFOLLOW_LINKS);
        return linkUid == SYSTEM_UID && parentUid == SYSTEM_UID && (parentMode & GROUP_OTHER_WRITE) == 0;
    }

    private static void createPrivately(Path dir) throws IOException {
        if (Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        Path parent = dir.getParent();
        if (parent != null && !Files.exists(parent, LinkOption.NOFOLLOW_LINKS)) {
            createPrivately(parent);
        }
        try {
            if (POSIX) {
                Files.createDirectory(dir, PosixFilePermissions.asFileAttribute(EnumSet.of(
                        PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE)));
                // The umask may have removed bits but never adds any; set exactly 0700.
                Files.setPosixFilePermissions(dir, ownerOnlyDir());
            } else {
                Files.createDirectory(dir);
                restrictAcl(dir);
            }
        } catch (java.nio.file.FileAlreadyExistsException ignored) {
            // created concurrently; checked below
        }
    }

    static Set<PosixFilePermission> ownerOnlyDir() {
        return EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE);
    }

    /** Whoever owns a file we just created: the account this JVM runs as. */
    static UserPrincipal currentUser(Path near) throws IOException {
        Path probe = Files.createTempFile(near, ".owner", ".probe");
        try {
            return Files.getOwner(probe, LinkOption.NOFOLLOW_LINKS);
        } finally {
            Files.deleteIfExists(probe);
        }
    }

    private static void checkOwnAndPrivate(Path dir, UserPrincipal me) throws IOException {
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException(dir + " is not a directory");
        }
        UserPrincipal owner = Files.getOwner(dir, LinkOption.NOFOLLOW_LINKS);
        if (!owner.equals(me)) {
            throw new IOException(dir + " is owned by " + owner.getName() + ", not " + me.getName());
        }
        if (POSIX) {
            Set<PosixFilePermission> perms = Files.getPosixFilePermissions(dir, LinkOption.NOFOLLOW_LINKS);
            if (!perms.equals(ownerOnlyDir())) {
                // Ours, so we may tighten it.
                Files.setPosixFilePermissions(dir, ownerOnlyDir());
            }
        } else {
            restrictAcl(dir);
        }
    }

    private static void checkAncestor(Path p, UserPrincipal me) throws IOException {
        UserPrincipal owner = Files.getOwner(p, LinkOption.NOFOLLOW_LINKS);
        boolean trustedOwner = owner.equals(me) || uid(p) == SYSTEM_UID;
        if (!trustedOwner) {
            throw new IOException(p + " (above the helper cache) is owned by " + owner.getName() + "; another account could swap it");
        }
        int mode = mode(p);
        if ((mode & GROUP_OTHER_WRITE) != 0 && (mode & STICKY) == 0) {
            throw new IOException(p + " (above the helper cache) is writable by group or others (mode "
                    + Integer.toOctalString(mode & 07777) + ")");
        }
    }

    private static int uid(Path p) throws IOException {
        if (UNIX_VIEW) {
            return (Integer) Files.getAttribute(p, "unix:uid", LinkOption.NOFOLLOW_LINKS);
        }
        return "root".equals(Files.getOwner(p, LinkOption.NOFOLLOW_LINKS).getName()) ? SYSTEM_UID : -1;
    }

    /** Full mode bits including sticky; without the unix view, sticky is unknown (treated as unset). */
    static int mode(Path p) throws IOException {
        if (UNIX_VIEW) {
            return (Integer) Files.getAttribute(p, "unix:mode", LinkOption.NOFOLLOW_LINKS);
        }
        int m = 0;
        for (PosixFilePermission perm : Files.getPosixFilePermissions(p, LinkOption.NOFOLLOW_LINKS)) {
            m |= 1 << (8 - perm.ordinal());
        }
        return m;
    }

    /**
     * Replace {@code dir/name} atomically with {@code text}, readable by the owner only. Readers see
     * the old file or the new one, never a partial one.
     */
    public static void writeAtomic(Path dir, String name, String text) throws IOException {
        Path tmp = POSIX
                ? Files.createTempFile(dir, "." + name, ".partial", PosixFilePermissions.asFileAttribute(EnumSet.of(
                        PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE)))
                : Files.createTempFile(dir, "." + name, ".partial");
        try {
            try (java.nio.channels.FileChannel ch = java.nio.channels.FileChannel.open(tmp,
                    java.nio.file.StandardOpenOption.WRITE, java.nio.file.StandardOpenOption.TRUNCATE_EXISTING)) {
                ch.write(java.nio.ByteBuffer.wrap(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
                ch.force(true);
            }
            Files.move(tmp, dir.resolve(name), java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /** Windows: only the owner, full control, inherited by everything inside. */
    static void restrictAcl(Path dir) throws IOException {
        AclFileAttributeView view = Files.getFileAttributeView(dir, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        if (view == null) {
            return;
        }
        view.setAcl(WinAcl.ownerOnly(view.getOwner(), true));
    }
}
