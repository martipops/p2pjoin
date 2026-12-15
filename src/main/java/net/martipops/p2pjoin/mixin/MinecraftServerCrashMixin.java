package net.martipops.p2pjoin.mixin;

import net.martipops.p2pjoin.server.HostTunnel;
import net.minecraft.CrashReport;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A crash in the server loop skips the stopping event; stop the tunnel as soon as the crash is
 * handled, before the world is saved (dedicated servers use this base method; singleplayer worlds
 * override it, see {@link IntegratedServerCrashMixin}).
 */
@Mixin(MinecraftServer.class)
abstract class MinecraftServerCrashMixin {
    @Inject(method = "onServerCrash", at = @At("HEAD"))
    private void p2pjoin$stopTunnelOnCrash(CrashReport report, CallbackInfo ci) {
        HostTunnel.serverCrashed((MinecraftServer) (Object) this);
    }
}
