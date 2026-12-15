package net.martipops.p2pjoin.core;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * The client's own small settings, {@code config/p2pjoin-client.properties}: whether the code is hidden
 * on the P2P screen (for streaming), and which one-time hints were shown. Nothing secret.
 *
 * <p>Fail safe for streamers: a missing file means the defaults (code shown), but a file that exists and
 * can't be read means the code is hidden, since it may have said so. A save that fails is logged and
 * reported by {@link #saveFailed()}, so the screen can say the setting only lasts until the game quits.
 * Nothing here throws.
 */
public final class ClientPrefs {
    public static final String FILE = "p2pjoin-client.properties";
    static final String HIDE_CODE = "hideCode";
    static final String HOST_HINT = "hint.host.shown";
    static final String JOIN_HINT = "hint.join.shown";

    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger("p2pjoin");

    private final Path file;
    private final Properties p = new Properties();
    private volatile boolean saveFailed;

    private ClientPrefs(Path file) {
        this.file = file;
    }

    public static ClientPrefs load(Path file) {
        ClientPrefs c = new ClientPrefs(file);
        try {
            // Only a definite "no such file" is a first run; anything else there is read, and fails closed.
            if (!Files.notExists(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                c.p.load(new StringReader(Files.readString(file, StandardCharsets.UTF_8)));
            }
        } catch (IOException | RuntimeException e) {
            c.p.clear();
            c.p.setProperty(HIDE_CODE, "true"); // it may have said hidden: don't show the code on a stream
            LOG.warn("P2P: can't read {} ({}); the join code stays hidden until you choose Show code",
                    file.getFileName(), e.getClass().getSimpleName());
        }
        return c;
    }

    /** The last save failed: settings changed since only last until the game quits. */
    public boolean saveFailed() {
        return saveFailed;
    }

    public synchronized boolean hideCode() {
        return flag(HIDE_CODE);
    }

    public synchronized void hideCode(boolean hide) {
        set(HIDE_CODE, hide);
    }

    /** True the first time only: show the host hint now. */
    public synchronized boolean firstHostHint() {
        return once(HOST_HINT);
    }

    /** True the first time only: show the join hint now. */
    public synchronized boolean firstJoinHint() {
        return once(JOIN_HINT);
    }

    private boolean once(String key) {
        if (flag(key)) {
            return false;
        }
        set(key, true);
        return true;
    }

    private boolean flag(String key) {
        return Boolean.parseBoolean(p.getProperty(key, "false").trim());
    }

    private void set(String key, boolean v) {
        p.setProperty(key, Boolean.toString(v));
        save();
    }

    private void save() {
        try {
            StringWriter w = new StringWriter();
            p.store(w, "P2P Join client settings");
            Path dir = file.toAbsolutePath().getParent();
            Files.createDirectories(dir);
            Path tmp = Files.createTempFile(dir, "." + file.getFileName(), ".partial");
            try {
                Files.writeString(tmp, w.toString(), StandardCharsets.UTF_8);
                Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(tmp);
            }
            saveFailed = false;
        } catch (IOException | RuntimeException e) {
            saveFailed = true; // the setting still holds for this session
            LOG.warn("P2P: can't save {} ({}); the setting lasts until the game quits",
                    file.getFileName(), e.getClass().getSimpleName());
        }
    }
}
