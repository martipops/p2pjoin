package net.martipops.p2pjoin.neoforge;

import java.nio.file.Path;
import java.util.IdentityHashMap;
import java.util.Map;
import net.martipops.p2pjoin.Config;
import net.martipops.p2pjoin.P2PJoin;
import net.martipops.p2pjoin.Platform;
import net.martipops.p2pjoin.client.ClientUi;
import net.minecraft.client.gui.components.AbstractWidget;
import net.martipops.p2pjoin.server.DevCrashHook;
import net.martipops.p2pjoin.server.HostTunnel;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.common.ModConfigSpec;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/** NeoForge entry point: binds the platform and config/p2pjoin-common.toml, and forwards the events. */
@Mod(P2PJoin.MODID)
public final class P2PJoinNeoForge {
    private static final String CONFIG_FILE = P2PJoin.MODID + "-common.toml";

    public P2PJoinNeoForge(ModContainer container) {
        Platform.bind(new Platform() {
            @Override
            public Path gameDir() {
                return FMLPaths.GAMEDIR.get();
            }

            @Override
            public boolean isProduction() {
                return FMLEnvironment.isProduction();
            }

            @Override
            public boolean isClient() {
                return FMLEnvironment.getDist().isClient();
            }

            @Override
            public String configFile() {
                return CONFIG_FILE;
            }
        });
        // The same file on every version: NeoForge 26.3 renamed the COMMON type LOCAL (and would name the file after it).
        container.registerConfig(localConfigType(), spec(), CONFIG_FILE);
        NeoForge.EVENT_BUS.addListener((ServerStartedEvent e) -> HostTunnel.onStarted(e.getServer()));
        NeoForge.EVENT_BUS.addListener((ServerStoppingEvent e) -> HostTunnel.onStopping(e.getServer()));
        NeoForge.EVENT_BUS.addListener((ServerStoppedEvent e) -> HostTunnel.onStopped(e.getServer()));
        NeoForge.EVENT_BUS.addListener((RegisterCommandsEvent e) -> HostTunnel.registerCommands(e.getDispatcher()));
        if (!FMLEnvironment.isProduction() && Boolean.getBoolean(DevCrashHook.PROPERTY)) {
            NeoForge.EVENT_BUS.addListener((ServerTickEvent.Post e) -> {
                try {
                    DevCrashHook.onTick();
                } catch (java.io.IOException ex) {
                    throw new java.io.UncheckedIOException(ex);
                }
            });
        }
        if (FMLEnvironment.getDist().isClient()) {
            Client.register();
        }
    }

    /** COMMON up to NeoForge 26.1, LOCAL from 26.3 (this source isn't run through Stonecutter). */
    private static ModConfig.Type localConfigType() {
        for (ModConfig.Type t : ModConfig.Type.values()) {
            if (t.name().equals("COMMON") || t.name().equals("LOCAL")) {
                return t;
            }
        }
        throw new IllegalStateException("p2pjoin: NeoForge has no COMMON or LOCAL config type");
    }

    /** The settings as a ModConfigSpec: the same file and keys as before the loaders were split. */
    private static ModConfigSpec spec() {
        ModConfigSpec.Builder b = new ModConfigSpec.Builder();
        Map<Config.Setting<?>, ModConfigSpec.ConfigValue<?>> values = new IdentityHashMap<>();
        for (Config.Setting<?> s : Config.ALL) {
            b.comment(s.comment.toArray(String[]::new));
            ModConfigSpec.ConfigValue<?> v = switch (s) {
                case Config.Bool bool -> b.define(bool.key, (boolean) bool.def);
                case Config.Int i -> b.defineInRange(i.key, (int) i.def, i.min, i.max);
                case Config.Str str -> b.define(str.key, str.def);
            };
            values.put(s, v);
        }
        ModConfigSpec spec = b.build();
        Config.bind(new Config.Source() {
            @Override
            @SuppressWarnings("unchecked")
            public <T> T get(Config.Setting<T> s) {
                return (T) values.get(s).get();
            }
        });
        return spec;
    }

    /** Client-only classes, kept out of the dedicated server's class loading. */
    private static final class Client {
        static void register() {
            ClientUi.init();
            NeoForge.EVENT_BUS.addListener((ScreenEvent.Init.Post e) -> {
                for (AbstractWidget b : ClientUi.buttons(e.getScreen(), e.getListenersList())) {
                    e.addListener(b);
                }
            });
        }
    }
}
