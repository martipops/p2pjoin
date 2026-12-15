package net.martipops.p2pjoin.core;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The hide-code toggle and the one-time hints survive a restart; a bad file is just the defaults. */
class ClientPrefsTest {
    @TempDir
    Path dir;

    @Test
    void remembered() {
        Path f = dir.resolve("config").resolve(ClientPrefs.FILE);
        ClientPrefs c = ClientPrefs.load(f);
        assertFalse(c.hideCode(), "the code is shown by default");
        assertTrue(c.firstHostHint());
        assertFalse(c.firstHostHint());
        c.hideCode(true);
        ClientPrefs again = ClientPrefs.load(f);
        assertTrue(again.hideCode());
        assertFalse(again.firstHostHint());
        assertTrue(again.firstJoinHint());
    }

    @Test
    void aBrokenFileHidesTheCodeAndAFailedSaveIsReported() throws Exception {
        Path f = dir.resolve(ClientPrefs.FILE);
        Files.writeString(f, "hideCode=\\uZZZZ\n");
        ClientPrefs bad = ClientPrefs.load(f);
        assertTrue(bad.hideCode(), "unreadable: it may have said hidden, so hidden");
        assertFalse(bad.saveFailed());
        Path missing = dir.resolve("none.properties");
        assertFalse(ClientPrefs.load(missing).hideCode(), "no file at all: the default, shown");
        Path blocked = dir.resolve("adir");
        Files.createDirectory(blocked);
        ClientPrefs d = ClientPrefs.load(blocked);
        assertTrue(d.hideCode(), "something there that isn't a readable file: hidden");
        d.hideCode(true); // can't save over a directory: still holds for the session, and says so
        assertTrue(d.hideCode());
        assertTrue(d.saveFailed());
    }
}
