package net.martipops.p2pjoin.mixin;

import org.spongepowered.asm.mixin.Mixin;
import net.minecraft.client.server.IntegratedServer;
//? if >=26.3 {
/*import net.martipops.p2pjoin.server.HostTunnel;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
*///?}

/**
 * 26.3+: World Options can unpublish a running world (multiplayer Off, or a new port or scope, which
 * unpublishes first), stopping its listener while the server keeps running. Its P2P tunnel then points at a
 * listener that is gone: {@link HostTunnel#worldUnpublished} closes it. Before 26.3 a world can't be
 * unpublished, and this mixin is empty.
 */
@Mixin(IntegratedServer.class)
abstract class IntegratedServerUnpublishMixin {
    //? if >=26.3 {
    /*@Inject(method = "unpublishServer", at = @At("RETURN"))
    private void p2pjoin$closeTunnel(CallbackInfoReturnable<Boolean> cir) {
        if (cir.getReturnValueZ()) {
            HostTunnel.worldUnpublished((IntegratedServer) (Object) this);
        }
    }
    *///?}
}
