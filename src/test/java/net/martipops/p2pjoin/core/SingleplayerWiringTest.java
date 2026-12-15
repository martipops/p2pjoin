package net.martipops.p2pjoin.core;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * Guards for the singleplayer host wiring that only a running game exercises (the dev runs in the
 * README did): a P2P-only publish builds no LAN pinger and binds 127.0.0.1, and a crashed server
 * stops its tunnel without waiting for the stopping event.
 */
class SingleplayerWiringTest {
    private static final Path SRC = Path.of("src/main/java/net/martipops/p2pjoin");

    private static String read(String rel) throws Exception {
        return Files.readString(SRC.resolve(rel));
    }

    @Test
    void aP2POnlyPublishBuildsNoLanPingerAndBindsLoopbackV4() throws Exception {
        String mixin = read("mixin/IntegratedServerPublishMixin.java");
        String code = mixin.replaceAll("(?s)/\\*.*?\\*/", "");
        assertFalse(code.contains("LanServerPinger"), "no pinger (and its wildcard UDP socket) in our publish path");
        assertTrue(code.contains("startTcpServerListener(OpenToP2P.LOOPBACK_V4, port)"));
        assertTrue(code.contains("cir.setReturnValue(true)") && code.contains("@At(\"HEAD\")"),
                "our publish replaces vanilla's for a P2P-only publish");
        String open = read("client/OpenToP2P.java").replaceAll("(?s)/\\*.*?\\*/", "");
        assertFalse(open.contains("HttpUtil.getAvailablePort"), "the port is probed on loopback, not every address");
        assertTrue(open.contains("new java.net.ServerSocket(0, 1, LOOPBACK_V4)"));
    }

    @Test
    void aCrashedServerStopsItsTunnelAndEveryStopPathIsHooked() throws Exception {
        String config = Files.readString(Path.of("src/main/resources/p2pjoin.mixins.json"));
        assertTrue(config.contains("\"MinecraftServerCrashMixin\""), "dedicated servers");
        assertTrue(config.contains("\"IntegratedServerCrashMixin\""), "singleplayer worlds override onServerCrash");
        for (String m : new String[] {"mixin/MinecraftServerCrashMixin.java", "mixin/IntegratedServerCrashMixin.java"}) {
            String s = read(m);
            assertTrue(s.contains("method = \"onServerCrash\"") && s.contains("HostTunnel.serverCrashed("), m);
        }
        String host = read("server/HostTunnel.java");
        assertTrue(host.contains("public static void onStopping(ServerStoppingEvent event) {\n        serverGone("));
        assertTrue(host.contains("public static void onStopped(ServerStoppedEvent event) {\n        serverGone("));
    }

    @Test
    void theDevCrashHookIsNeverRegisteredInProduction() throws Exception {
        String mod = read("P2PJoin.java");
        assertTrue(mod.contains("if (!FMLEnvironment.isProduction() && Boolean.getBoolean(DevCrashHook.PROPERTY))"));
    }
}
