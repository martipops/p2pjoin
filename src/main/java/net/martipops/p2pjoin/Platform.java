package net.martipops.p2pjoin;

import java.nio.file.Path;

/** What the shared code needs from the loader (NeoForge or Fabric), bound by its entry point. */
public interface Platform {
    /** The game folder (the server's folder on a dedicated server). */
    Path gameDir();

    /** False in a development run (the gradle runs), true in a real game. */
    boolean isProduction();

    /** True on the game client (it may also run an integrated server). */
    boolean isClient();

    /** The mod's config file in config/: p2pjoin-common.toml (NeoForge) or p2pjoin-common.properties (Fabric). */
    String configFile();

    static Platform get() {
        Platform p = Holder.platform;
        if (p == null) {
            throw new IllegalStateException("p2pjoin: no loader platform bound yet");
        }
        return p;
    }

    static void bind(Platform p) {
        Holder.platform = p;
    }

    final class Holder {
        private static volatile Platform platform;

        private Holder() {}
    }
}
