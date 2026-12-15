package net.martipops.p2pjoin;

import net.neoforged.neoforge.common.ModConfigSpec;

/** config/p2pjoin-common.toml. Server-side settings only matter on the server. */
public final class Config {
    private static final ModConfigSpec.Builder B = new ModConfigSpec.Builder();

    public static final ModConfigSpec.BooleanValue HOST_ENABLED = B
            .comment("Dedicated server: open the P2P tunnel and print a join code on start.")
            .define("host.enabled", true);
    public static final ModConfigSpec.BooleanValue ALLOW_OPEN_SERVER = B
            .comment("Start the tunnel even if online-mode is off (a dedicated server or a singleplayer world) or the",
                    "whitelist isn't enforced (dedicated server). Anyone with the join code could then join as anyone. Only for testing.")
            .define("host.allowOpenServer", false);
    public static final ModConfigSpec.IntValue HOST_UDP_PORT = B
            .comment("UDP port for the host's tunnel (0 = random each start). The join code does not depend on it.")
            .defineInRange("host.udpPort", 0, 0, 65535);
    public static final ModConfigSpec.IntValue MAX_CONNS = B
            .comment("Host (dedicated server or singleplayer world): players admitted through the tunnel at once.")
            .defineInRange("host.maxConnections", 32, 1, 10000);
    public static final ModConfigSpec.ConfigValue<String> RELAY_URL = B
            .comment("Relay for when a direct path can't be punched. Empty = n0's public relays.",
                    "Set the same value on the server and every player, e.g. https://relay.example.net./")
            .define("relayUrl", "");

    public static final ModConfigSpec SPEC = B.build();

    private Config() {}
}
