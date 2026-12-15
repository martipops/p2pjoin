package net.martipops.p2pjoin;

import java.nio.file.Path;
import net.martipops.p2pjoin.server.DevCrashHook;
import net.martipops.p2pjoin.server.HostTunnel;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.common.NeoForge;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Mod(P2PJoin.MODID)
public final class P2PJoin {
    public static final String MODID = "p2pjoin";
    public static final Logger LOG = LoggerFactory.getLogger(MODID);

    public P2PJoin(ModContainer container) {
        container.registerConfig(ModConfig.Type.COMMON, Config.SPEC);
        NeoForge.EVENT_BUS.register(HostTunnel.class);
        if (!FMLEnvironment.isProduction() && Boolean.getBoolean(DevCrashHook.PROPERTY)) {
            NeoForge.EVENT_BUS.register(DevCrashHook.class);
        }
        if (FMLEnvironment.getDist().isClient()) {
            NeoForge.EVENT_BUS.register(net.martipops.p2pjoin.client.OpenToP2P.class);
        }
    }

    /** Where the mod keeps its helper binary and the server key: {@code <game dir>/p2pjoin}. */
    public static Path workDir() {
        return FMLPaths.GAMEDIR.get().resolve(MODID);
    }
}
