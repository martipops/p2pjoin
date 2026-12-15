package net.martipops.p2pjoin.mixin;

import net.martipops.p2pjoin.server.HostTunnel;
import net.minecraft.CrashReport;
import net.minecraft.client.server.IntegratedServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A singleplayer world that crashes in a tick skips the stopping event, and right after this method
 * the game itself crashes. Stop the world's tunnel first, before the client is told.
 */
@Mixin(IntegratedServer.class)
abstract class IntegratedServerCrashMixin {
    @Inject(method = "onServerCrash", at = @At("HEAD"))
    private void p2pjoin$stopTunnelOnCrash(CrashReport report, CallbackInfo ci) {
        HostTunnel.serverCrashed((IntegratedServer) (Object) this);
    }
}
