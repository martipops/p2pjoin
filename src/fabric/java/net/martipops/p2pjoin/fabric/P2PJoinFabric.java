package net.martipops.p2pjoin.fabric;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.martipops.p2pjoin.Config;
import net.martipops.p2pjoin.P2PJoin;
import net.martipops.p2pjoin.Platform;
import net.martipops.p2pjoin.core.LogSafe;
import net.martipops.p2pjoin.core.PropertiesConfig;
import net.martipops.p2pjoin.server.DevCrashHook;
import net.martipops.p2pjoin.server.HostTunnel;

/**
 * Fabric entry point (both sides): binds the platform and config/p2pjoin-common.properties, and forwards
 * Fabric API's server events. The pause-screen button is {@link P2PJoinFabricClient}.
 */
public final class P2PJoinFabric implements ModInitializer {
    private static final String CONFIG_FILE = P2PJoin.MODID + "-common.properties";

    @Override
    public void onInitialize() {
        FabricLoader loader = FabricLoader.getInstance();
        Platform.bind(new Platform() {
            @Override
            public Path gameDir() {
                return loader.getGameDir();
            }

            @Override
            public boolean isProduction() {
                return !loader.isDevelopmentEnvironment();
            }

            @Override
            public boolean isClient() {
                return loader.getEnvironmentType() == EnvType.CLIENT;
            }

            @Override
            public String configFile() {
                return CONFIG_FILE;
            }
        });
        Path file = loader.getConfigDir().resolve(CONFIG_FILE);
        // Never throws; a bad file keeps hosting off (PropertiesConfig).
        PropertiesConfig config = PropertiesConfig.load(file);
        for (String w : config.warnings()) {
            P2PJoin.LOG.warn("P2P config {}: {}", CONFIG_FILE, LogSafe.text(w));
        }
        Config.bind(config);
        ServerLifecycleEvents.SERVER_STARTED.register(HostTunnel::onStarted);
        ServerLifecycleEvents.SERVER_STOPPING.register(HostTunnel::onStopping);
        ServerLifecycleEvents.SERVER_STOPPED.register(HostTunnel::onStopped);
        CommandRegistrationCallback.EVENT.register((dispatcher, context, selection) -> HostTunnel.registerCommands(dispatcher));
        if (loader.isDevelopmentEnvironment() && Boolean.getBoolean(DevCrashHook.PROPERTY)) {
            ServerTickEvents.END_SERVER_TICK.register(server -> {
                try {
                    DevCrashHook.onTick();
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        }
    }
}
