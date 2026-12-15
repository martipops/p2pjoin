package net.martipops.p2pjoin.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import net.martipops.p2pjoin.Config;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Fabric's config/p2pjoin-common.properties: same keys and defaults as NeoForge's toml. */
class PropertiesConfigTest {
    @TempDir Path dir;

    @Test
    void aMissingFileIsWrittenWithEveryDefaultAndItsComment() throws Exception {
        Path f = dir.resolve("config/p2pjoin-common.properties");
        PropertiesConfig c = PropertiesConfig.load(f);
        assertEquals(List.of(), c.warnings());
        for (Config.Setting<?> s : Config.ALL) {
            assertEquals(s.def, c.get(s), s.key);
        }
        String text = Files.readString(f);
        assertTrue(text.contains("host.enabled=true\n") && text.contains("host.maxConnections=32\n")
                && text.contains("relayUrl=\n") && text.contains("# Range: 1 ~ 10000\n"), text);
        assertTrue(text.contains("# " + Config.ALLOW_OPEN_SERVER.comment.get(0)));
    }

    @Test
    void goodValuesAreReadBadOnesFallBackAndTheFileIsCompleted() throws Exception {
        Path f = dir.resolve("p.properties");
        Files.writeString(f, "host.allowOpenServer = TRUE\nhost.maxConnections=0\nhost.udpPort=40000\n"
                + "relayUrl=https://relay.example.net./\n");
        PropertiesConfig c = PropertiesConfig.load(f);
        assertEquals(true, c.get(Config.ALLOW_OPEN_SERVER));
        assertEquals(32, c.get(Config.MAX_CONNS), "0 is out of range: the default");
        assertEquals(40000, c.get(Config.HOST_UDP_PORT));
        assertEquals("https://relay.example.net./", c.get(Config.RELAY_URL));
        assertEquals(true, c.get(Config.HOST_ENABLED), "missing: the default");
        assertEquals(1, c.warnings().size(), c.warnings().toString());
        String text = Files.readString(f);
        assertTrue(text.contains("host.enabled=true\n") && text.contains("host.udpPort=40000\n")
                && text.contains("host.maxConnections=32\n"), "rewritten with every key, good values kept: " + text);
        assertEquals(40000, PropertiesConfig.load(f).get(Config.HOST_UDP_PORT), "and it reads back the same");
    }

    @Test
    void aCompleteGoodFileIsLeftAlone() throws Exception {
        Path f = dir.resolve("p.properties");
        PropertiesConfig.load(f);
        String before = Files.readString(f) + "# a hand-written note\n";
        Files.writeString(f, before);
        PropertiesConfig.load(f);
        assertEquals(before, Files.readString(f));
    }

    /** A file the completion can't be written to keeps what it says: host.enabled=false stays off. */
    @Test
    void aReadOnlyPartialFileKeepsHostingOff() throws Exception {
        Path f = dir.resolve("p.properties");
        Files.writeString(f, "host.enabled=false\n");
        Files.setPosixFilePermissions(f, java.nio.file.attribute.PosixFilePermissions.fromString("r--r--r--"));
        PropertiesConfig c = PropertiesConfig.load(f);
        assertEquals(false, c.get(Config.HOST_ENABLED));
        assertEquals(1, c.warnings().size(), c.warnings().toString());
        assertTrue(c.warnings().get(0).contains("could not be completed"), c.warnings().toString());
        assertEquals("host.enabled=false\n", Files.readString(f), "left as it was");
    }

    /** Properties.load throws IllegalArgumentException for a bad \\u escape: hosting off, the file untouched. */
    @Test
    void aMalformedFileKeepsHostingOffAndIsLeftAlone() throws Exception {
        Path f = dir.resolve("p.properties");
        String bad = "host.enabled=true\nrelayUrl=https://r.example/\\uZZZZ\n";
        Files.writeString(f, bad);
        PropertiesConfig c = PropertiesConfig.load(f);
        assertEquals(false, c.get(Config.HOST_ENABLED), "never on from a file we couldn't read");
        assertEquals(Config.RELAY_URL.def, c.get(Config.RELAY_URL));
        assertTrue(c.warnings().get(0).contains("hosting stays off"), c.warnings().toString());
        assertEquals(bad, Files.readString(f));
    }

    @Test
    void aMistypedHostEnabledReadsAsOff() throws Exception {
        Path f = dir.resolve("p.properties");
        Files.writeString(f, "host.enabled=flase\n");
        PropertiesConfig c = PropertiesConfig.load(f);
        assertEquals(false, c.get(Config.HOST_ENABLED));
        assertTrue(Files.readString(f).contains("host.enabled=false\n"), "and the completed file says so");
    }

    /**
     * A file behind a parent we can't search: its existence is unknown, not absent. Hosting stays off and
     * nothing is written; the same through a symlink to it.
     */
    @Test
    void aFileWhoseLookupFailsKeepsHostingOffAndIsLeftAlone() throws Exception {
        Path parent = Files.createDirectory(dir.resolve("locked"));
        Path f = parent.resolve("p.properties");
        Files.writeString(f, "host.enabled=false\n");
        Path link = Files.createSymbolicLink(dir.resolve("link.properties"), f);
        Files.setPosixFilePermissions(parent, java.nio.file.attribute.PosixFilePermissions.fromString("---------"));
        try {
            for (Path p : List.of(f, link)) {
                PropertiesConfig c = PropertiesConfig.load(p);
                assertEquals(false, c.get(Config.HOST_ENABLED), p.toString());
                assertTrue(c.warnings().get(0).contains("hosting stays off"), c.warnings().toString());
            }
        } finally {
            Files.setPosixFilePermissions(parent, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        }
        assertEquals("host.enabled=false\n", Files.readString(f), "left as it was");
        assertTrue(Files.isSymbolicLink(link), "the link is not replaced by a new file");
    }

    @Test
    void aDanglingSymlinkIsNotAFirstRun() throws Exception {
        Path link = Files.createSymbolicLink(dir.resolve("p.properties"), dir.resolve("gone.properties"));
        PropertiesConfig c = PropertiesConfig.load(link);
        assertEquals(false, c.get(Config.HOST_ENABLED));
        assertTrue(Files.notExists(dir.resolve("gone.properties")), "nothing written through the link");
    }
}
