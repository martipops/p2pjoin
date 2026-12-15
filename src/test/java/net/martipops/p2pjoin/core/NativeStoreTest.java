package net.martipops.p2pjoin.core;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** P1: the helper is run only from a private directory, and only after its full hash matches the jar's manifest. */
class NativeStoreTest {
    static final String PLATFORM = "linux-x86_64";
    static final byte[] BINARY = "#!/bin/sh\necho pretend helper\n".getBytes(StandardCharsets.UTF_8);

    @TempDir Path tmp;
    Path root;
    Map<String, byte[]> jar;

    @BeforeEach
    void setUp() throws IOException {
        Path base = tmp.resolve("base");
        Files.createDirectory(base, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        root = base.resolve("p2pjoin").resolve("helpers");
        jar = new HashMap<>();
        jar.put("natives/" + PLATFORM + "/p2pjoin-helper", BINARY);
        jar.put("natives/manifest.json", manifest(NativeStore.sha256(BINARY), BINARY.length));
    }

    static byte[] manifest(String sha, long size) {
        return ("{\"source_digest\":\"x\",\"platforms\":{\"" + PLATFORM + "\":{\"file\":\"p2pjoin-helper\",\"sha256\":\""
                + sha + "\",\"size\":" + size + "}}}").getBytes(StandardCharsets.UTF_8);
    }

    NativeStore store() {
        Function<String, InputStream> res = n -> jar.containsKey(n) ? new ByteArrayInputStream(jar.get(n)) : null;
        return new NativeStore(root, res, PLATFORM);
    }

    /** Verify, take the path, release the handle (the tests only look at the file). */
    static Path exe(NativeStore st) throws IOException {
        try (NativeStore.Verified v = st.verifiedExecutable()) {
            return v.path();
        }
    }

    @Test
    void theHashIsTakenThroughTheHeldHandle() throws IOException {
        // The handle returned is the one the hash was read through: its bytes are the manifest's.
        try (NativeStore.Verified v = store().verifiedExecutable()) {
            java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(BINARY.length);
            v.held().read(b, 0);
            assertArrayEquals(BINARY, b.array());
        }
    }

    static String perms(Path p) throws IOException {
        return PosixFilePermissions.toString(Files.getPosixFilePermissions(p, LinkOption.NOFOLLOW_LINKS));
    }

    @Test
    void extractsIntoPrivateDirectories() throws IOException {
        Path exe = exe(store());
        assertArrayEquals(BINARY, Files.readAllBytes(exe));
        assertEquals("r-x------", perms(exe));
        assertEquals("rwx------", perms(exe.getParent()));
        assertEquals("rwx------", perms(root));
        assertEquals("rwx------", perms(root.getParent()));
        assertTrue(exe.startsWith(root.toRealPath()));
    }

    @Test
    void tamperedCacheIsReplacedBeforeEveryStart() throws IOException {
        Path exe = exe(store());
        byte[] evil = BINARY.clone();
        evil[evil.length - 2] = 'X'; // same size, different bytes
        exe.toFile().setWritable(true, true);
        Files.write(exe, evil);
        Path again = exe(store());
        assertEquals(exe, again);
        assertArrayEquals(BINARY, Files.readAllBytes(again), "same-size substitution is caught by the hash");
    }

    @Test
    void symlinkedCacheFileIsReplaced() throws IOException {
        Path exe = exe(store());
        Path elsewhere = tmp.resolve("evil");
        Files.write(elsewhere, BINARY);
        Files.delete(exe);
        Files.createSymbolicLink(exe, elsewhere);
        Path again = exe(store());
        assertFalse(Files.isSymbolicLink(again));
        assertArrayEquals(BINARY, Files.readAllBytes(again));
    }

    @Test
    void groupWritableCacheFileIsReplaced() throws IOException {
        Path exe = exe(store());
        Files.setPosixFilePermissions(exe, PosixFilePermissions.fromString("rwxrwx---"));
        Path again = exe(store());
        assertEquals("r-x------", perms(again));
    }

    @Test
    void refusesASymlinkedCacheDirectory() throws IOException {
        Path real = tmp.resolve("real");
        Files.createDirectories(real);
        Files.createDirectories(root.getParent());
        Files.createSymbolicLink(root, real);
        IOException e = assertThrows(IOException.class, () -> store().verifiedExecutable());
        assertTrue(e.getMessage().contains("symlink") || e.getMessage().contains("owned"), e.getMessage());
    }

    @Test
    void refusesAWorldWritableAncestor() throws IOException {
        Path shared = tmp.resolve("shared");
        Files.createDirectory(shared);
        Files.setPosixFilePermissions(shared, PosixFilePermissions.fromString("rwxrwxrwx")); // not sticky
        root = shared.resolve("p2pjoin").resolve("helpers");
        IOException e = assertThrows(IOException.class, () -> store().verifiedExecutable());
        assertTrue(e.getMessage().contains("writable by group or others"), e.getMessage());
    }

    @Test
    void tightensItsOwnLooseDirectory() throws IOException {
        Files.createDirectories(root);
        Files.setPosixFilePermissions(root, PosixFilePermissions.fromString("rwxr-xr-x"));
        exe(store());
        assertEquals("rwx------", perms(root));
    }

    @Test
    void refusesJarBytesThatDoNotMatchTheManifest() {
        jar.put("natives/" + PLATFORM + "/p2pjoin-helper", "something else".getBytes(StandardCharsets.UTF_8));
        IOException e = assertThrows(IOException.class, () -> store().verifiedExecutable());
        assertTrue(e.getMessage().contains("does not match"), e.getMessage());
    }

    @Test
    void refusesMissingPlatformOrManifest() {
        assertThrows(IOException.class, () -> new NativeStore(root, n -> null, PLATFORM).verifiedExecutable());
        Function<String, InputStream> res = n -> jar.containsKey(n) ? new ByteArrayInputStream(jar.get(n)) : null;
        IOException e = assertThrows(IOException.class, () -> new NativeStore(root, res, "macos-aarch64").verifiedExecutable());
        assertTrue(e.getMessage().contains("no helper for macos-aarch64"));
    }

    @Test
    void refusesABadManifestEntry() {
        jar.put("natives/manifest.json", manifest("not-a-hash", BINARY.length));
        assertThrows(IOException.class, () -> store().verifiedExecutable());
    }

    // ---- The expected owner comes from outside the file; links on the path are refused ----

    @Test
    void filesNotOwnedByTheJvmsAccountAreRefused() throws IOException {
        // As on Windows: the expected owner is given (there: from the OS), not taken from the file.
        // Here we claim to be root, so our own (correctly made) copy is "someone else's" and must not run.
        java.nio.file.attribute.UserPrincipal root = tmp.getFileSystem().getUserPrincipalLookupService().lookupPrincipalByName("root");
        Function<String, InputStream> res = n -> jar.containsKey(n) ? new ByteArrayInputStream(jar.get(n)) : null;
        NativeStore st = new NativeStore(tmp.resolve("base").resolve("helpers"), res, PLATFORM,
                new NativeStore.Layout(java.util.Set.of(), false, () -> root));
        IOException e = assertThrows(IOException.class, () -> exe(st));
        assertTrue(e.getMessage().contains("changed while it was being written"), e.getMessage());
    }

    @Test
    void aSymlinkAnywhereOnThePathIsRefusedBeforeAnythingIsCreated() throws IOException {
        // The cache root's parent is a link (ours). Nothing may be created through it.
        Path real = Files.createDirectory(tmp.resolve("real"),
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        Path link = Files.createSymbolicLink(tmp.resolve("link"), real);
        Function<String, InputStream> res = n -> jar.containsKey(n) ? new ByteArrayInputStream(jar.get(n)) : null;
        NativeStore st = new NativeStore(link.resolve("p2pjoin").resolve("helpers"), res, PLATFORM);
        IOException e = assertThrows(IOException.class, () -> exe(st));
        assertTrue(e.getMessage().contains("symlink"), e.getMessage());
        try (var listing = Files.list(real)) {
            assertEquals(0, listing.count(), "nothing created through the link");
        }
    }
}
