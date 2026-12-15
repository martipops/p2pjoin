package net.martipops.p2pjoin.core;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PrivateDirTest {
    @TempDir Path tmp;

    @Test
    void writeAtomicIsPrivateAndReplaces() throws IOException {
        Path dir = PrivateDir.ensure(tmp.resolve("p2pjoin"), false);
        PrivateDir.writeAtomic(dir, "join-code.txt", "one\n");
        PrivateDir.writeAtomic(dir, "join-code.txt", "two\n");
        Path f = dir.resolve("join-code.txt");
        assertEquals("two\n", Files.readString(f));
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(f)));
        try (var s = Files.list(dir)) {
            assertEquals(1, s.count(), "no temp files left");
        }
    }

    @Test
    void ensureMakesAndTightensDirectories() throws IOException {
        Path d = tmp.resolve("a/b");
        Path real = PrivateDir.ensure(d, true);
        assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(real)));
        Files.setPosixFilePermissions(real, PosixFilePermissions.fromString("rwxrwxrwx"));
        PrivateDir.ensure(d, false);
        assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(real)));
    }

    @Test
    void ensureRefusesASymlink() throws IOException {
        Path real = Files.createDirectory(tmp.resolve("real"));
        Path link = Files.createSymbolicLink(tmp.resolve("link"), real);
        assertThrows(IOException.class, () -> PrivateDir.ensure(link, false));
    }

    @Test
    void ensureRefusesALinkInTheMiddleOfThePath() throws IOException {
        Path base = tmp.toRealPath();
        Path real = Files.createDirectory(base.resolve("real"));
        Files.createSymbolicLink(base.resolve("mid"), real);
        IOException e = assertThrows(IOException.class, () -> PrivateDir.ensure(base.resolve("mid").resolve("a").resolve("b"), false));
        assertTrue(e.getMessage().contains("mid") && e.getMessage().contains("symlink"), e.getMessage());
        assertFalse(Files.exists(real.resolve("a")), "nothing created through the link");
    }
}
