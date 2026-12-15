package net.martipops.p2pjoin;

import java.util.List;
import java.util.function.Supplier;

/**
 * The mod's settings, the same on every loader: NeoForge keeps them in config/p2pjoin-common.toml
 * (its ModConfigSpec), Fabric in config/p2pjoin-common.properties ({@code core.PropertiesConfig}).
 * The loader binds a {@link Source} at start; until then each setting reads its default.
 * Server-side settings only matter on the server.
 */
public final class Config {
    /** Where the values come from: the loader's config file. */
    public interface Source {
        <T> T get(Setting<T> setting);
    }

    /** One setting: its key, default and the comment written above it in the file. */
    public abstract static sealed class Setting<T> implements Supplier<T> {
        public final String key;
        public final T def;
        public final List<String> comment;

        Setting(String key, T def, String... comment) {
            this.key = key;
            this.def = def;
            this.comment = List.of(comment);
        }

        @Override
        public T get() {
            return source.get(this);
        }

        /** The value for this text from a config file, or null if it isn't one. */
        public abstract T parse(String text);
    }

    public static final class Bool extends Setting<Boolean> {
        Bool(String key, boolean def, String... comment) {
            super(key, def, comment);
        }

        @Override
        public Boolean parse(String text) {
            return switch (text.trim().toLowerCase(java.util.Locale.ROOT)) {
                case "true" -> Boolean.TRUE;
                case "false" -> Boolean.FALSE;
                default -> null;
            };
        }
    }

    public static final class Int extends Setting<Integer> {
        public final int min;
        public final int max;

        Int(String key, int def, int min, int max, String... comment) {
            super(key, def, comment);
            this.min = min;
            this.max = max;
        }

        @Override
        public Integer parse(String text) {
            try {
                int v = Integer.parseInt(text.trim());
                return v >= min && v <= max ? v : null;
            } catch (NumberFormatException e) {
                return null;
            }
        }
    }

    public static final class Str extends Setting<String> {
        Str(String key, String def, String... comment) {
            super(key, def, comment);
        }

        @Override
        public String parse(String text) {
            return text.trim();
        }
    }

    public static final Bool HOST_ENABLED = new Bool("host.enabled", true,
            "Dedicated server: open the P2P tunnel and print a join code on start.");
    public static final Bool ALLOW_OPEN_SERVER = new Bool("host.allowOpenServer", false,
            "Start the tunnel even if online-mode is off (a dedicated server or a singleplayer world) or the",
            "whitelist isn't enforced (dedicated server). Anyone with the join code could then join as anyone. Only for testing.");
    public static final Int HOST_UDP_PORT = new Int("host.udpPort", 0, 0, 65535,
            "UDP port for the host's tunnel (0 = random each start). The join code does not depend on it.");
    public static final Int MAX_CONNS = new Int("host.maxConnections", 32, 1, 10000,
            "Host (dedicated server or singleplayer world): players admitted through the tunnel at once.");
    public static final Str RELAY_URL = new Str("relayUrl", "",
            "Relay for when a direct path can't be punched. Empty = n0's public relays.",
            "Set the same value on the server and every player, e.g. https://relay.example.net./");

    /** Every setting, in the order the config file lists them. */
    public static final List<Setting<?>> ALL = List.of(HOST_ENABLED, ALLOW_OPEN_SERVER, HOST_UDP_PORT, MAX_CONNS, RELAY_URL);

    private static volatile Source source = new Source() {
        @Override
        public <T> T get(Setting<T> s) {
            return s.def;
        }
    };

    /** Called once by the loader's entry point. */
    public static void bind(Source s) {
        source = s;
    }

    private Config() {}
}
