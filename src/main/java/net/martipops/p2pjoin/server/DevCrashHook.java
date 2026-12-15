package net.martipops.p2pjoin.server;

import java.nio.file.Files;
import java.nio.file.Path;
import net.martipops.p2pjoin.Platform;

/**
 * Dev runs only (registered when {@code p2pjoin.dev.crashHook} is set and not in production): when
 * the file {@code <game dir>/p2pjoin-dev-crash} appears, the next server tick throws, so the
 * crash path of the tunnel cleanup can be tested in a real integrated server.
 */
public final class DevCrashHook {
    public static final String PROPERTY = "p2pjoin.dev.crashHook";
    private static final String TRIGGER = "p2pjoin-dev-crash";

    private DevCrashHook() {}

    /** After each server tick (the loader's tick event). */
    public static void onTick() throws java.io.IOException {
        Path trigger = Platform.get().gameDir().resolve(TRIGGER);
        if (Files.deleteIfExists(trigger)) {
            throw new IllegalStateException("p2pjoin dev crash hook: a server tick crash on purpose");
        }
    }
}
