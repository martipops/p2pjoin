package net.martipops.p2pjoin;

import java.nio.file.Path;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** The mod's id, log and folder, shared by the loaders' entry points (src/neoforge, src/fabric). */
public final class P2PJoin {
    public static final String MODID = "p2pjoin";
    public static final Logger LOG = LoggerFactory.getLogger(MODID);

    private P2PJoin() {}

    /** Where the mod keeps its helper binary and the server key: {@code <game dir>/p2pjoin}. */
    public static Path workDir() {
        return Platform.get().gameDir().resolve(MODID);
    }
}
