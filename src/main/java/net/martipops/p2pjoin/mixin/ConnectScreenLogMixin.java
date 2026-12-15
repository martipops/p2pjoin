package net.martipops.p2pjoin.mixin;

import net.martipops.p2pjoin.core.LogSafe;
import net.minecraft.client.gui.screens.ConnectScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/** "Connecting to {host}, {port}": the host is the join code when joining by code. */
@Mixin(ConnectScreen.class)
abstract class ConnectScreenLogMixin {
    @ModifyArg(method = "connect", index = 1, at = @At(value = "INVOKE",
            target = "Lorg/slf4j/Logger;info(Ljava/lang/String;Ljava/lang/Object;Ljava/lang/Object;)V", remap = false))
    private Object p2pjoin$hideCode(Object host) {
        return LogSafe.text(host);
    }
}
