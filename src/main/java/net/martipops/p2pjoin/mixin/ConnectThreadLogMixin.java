package net.martipops.p2pjoin.mixin;

import net.martipops.p2pjoin.core.LogSafe;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/** The connector thread's "Couldn't connect to server: Unknown host {host}". */
@Mixin(targets = "net.minecraft.client.gui.screens.ConnectScreen$1")
abstract class ConnectThreadLogMixin {
    @ModifyArg(method = "run", index = 1, at = @At(value = "INVOKE",
            target = "Lorg/slf4j/Logger;error(Ljava/lang/String;Ljava/lang/Object;)V", remap = false))
    private Object p2pjoin$hideCode(Object host) {
        return LogSafe.text(host);
    }
}
