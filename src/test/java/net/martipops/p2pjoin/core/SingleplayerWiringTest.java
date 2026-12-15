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
        assertTrue(host.contains("public static void onStopping(MinecraftServer s) {\n        serverGone("));
        assertTrue(host.contains("public static void onStopped(MinecraftServer s) {\n        serverGone("));
    }

    private static final Path NEOFORGE = Path.of("src/neoforge/java/net/martipops/p2pjoin/neoforge/P2PJoinNeoForge.java");
    private static final Path FABRIC = Path.of("src/fabric/java/net/martipops/p2pjoin/fabric/P2PJoinFabric.java");
    private static final Path FABRIC_CLIENT = Path.of("src/fabric/java/net/martipops/p2pjoin/fabric/P2PJoinFabricClient.java");

    /** Both loaders forward every server event the host needs, the commands and the pause button. */
    @Test
    void bothLoadersForwardEveryHostEvent() throws Exception {
        String neo = Files.readString(NEOFORGE);
        for (String s : new String[] {"(ServerStartedEvent e) -> HostTunnel.onStarted(e.getServer())",
                "(ServerStoppingEvent e) -> HostTunnel.onStopping(e.getServer())",
                "(ServerStoppedEvent e) -> HostTunnel.onStopped(e.getServer())",
                "(RegisterCommandsEvent e) -> HostTunnel.registerCommands(e.getDispatcher())",
                "ClientUi.buttons(e.getScreen(), e.getListenersList())", "ClientUi.init()", "Platform.bind(", "Config.bind("}) {
            assertTrue(neo.contains(s), "NeoForge: " + s);
        }
        String fabric = Files.readString(FABRIC);
        for (String s : new String[] {"SERVER_STARTED.register(HostTunnel::onStarted)",
                "SERVER_STOPPING.register(HostTunnel::onStopping)", "SERVER_STOPPED.register(HostTunnel::onStopped)",
                "HostTunnel.registerCommands(dispatcher)", "Platform.bind(", "Config.bind("}) {
            assertTrue(fabric.contains(s), "Fabric: " + s);
        }
        String fabricClient = Files.readString(FABRIC_CLIENT);
        assertTrue(fabricClient.contains("ClientUi.buttons(screen, List.copyOf(widgets))"));
        assertTrue(fabricClient.contains("ClientUi.init()"));
        String ui = Files.readString(Path.of("src/main/java/net/martipops/p2pjoin/client/ClientUi.java"));
        assertTrue(ui.contains("OpenToP2P.pauseButton(screen, widgets)") && ui.contains("JoinByCodeScreen.multiplayerButton(screen)"));
    }

    /**
     * 26.3+: World Options can unpublish a running world. The hook closes the tunnel only after a successful
     * unpublish, only for the world that is open to P2P, through the same once-only cleanup as a stop.
     */
    @Test
    void anUnpublishedWorldClosesItsTunnel() throws Exception {
        String config = Files.readString(Path.of("src/main/resources/p2pjoin.mixins.json"));
        assertTrue(config.contains("\"IntegratedServerUnpublishMixin\""));
        String mixin = read("mixin/IntegratedServerUnpublishMixin.java");
        assertTrue(mixin.contains("@Inject(method = \"unpublishServer\", at = @At(\"RETURN\"))"));
        assertTrue(mixin.contains("if (cir.getReturnValueZ()) {\n            HostTunnel.worldUnpublished("));
        String host = read("server/HostTunnel.java");
        String body = host.substring(host.indexOf("public static void worldUnpublished(MinecraftServer s) {"));
        body = body.substring(0, body.indexOf("\n    }\n"));
        assertTrue(body.contains("if (!world || s == null || s != server) {\n                return;"), body);
        assertTrue(body.contains("serverGone(s);"), body);
    }

    @Test
    void theDevCrashHookIsNeverRegisteredInProduction() throws Exception {
        assertTrue(Files.readString(NEOFORGE).contains(
                "if (!FMLEnvironment.isProduction() && Boolean.getBoolean(DevCrashHook.PROPERTY))"));
        assertTrue(Files.readString(FABRIC).contains(
                "if (loader.isDevelopmentEnvironment() && Boolean.getBoolean(DevCrashHook.PROPERTY))"));
    }
}
