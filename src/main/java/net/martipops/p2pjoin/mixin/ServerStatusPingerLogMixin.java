package net.martipops.p2pjoin.mixin;

import net.martipops.p2pjoin.core.LogSafe;
import net.minecraft.client.multiplayer.ServerStatusPinger;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/** "Failed to ping server {address}" and "Can't ping {ip}: {reason}". */
@Mixin(ServerStatusPinger.class)
abstract class ServerStatusPingerLogMixin {
    private static final String ERROR2 = "Lorg/slf4j/Logger;error(Ljava/lang/String;Ljava/lang/Object;Ljava/lang/Object;)V";

    @ModifyArg(method = "pingServer", index = 1, at = @At(value = "INVOKE", target = ERROR2, remap = false))
    private Object p2pjoin$hideCodeInPing(Object address) {
        return LogSafe.text(address);
    }

    @ModifyArg(method = "onPingFailed", index = 1, at = @At(value = "INVOKE", target = ERROR2, remap = false))
    private Object p2pjoin$hideCodeInFailure(Object ip) {
        return LogSafe.text(ip);
    }
}
