package net.martipops.p2pjoin.mixin;

import net.martipops.p2pjoin.core.LogSafe;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/** "Invalid icon for server {name} ({ip})". */
@Mixin(targets = "net.minecraft.client.gui.screens.multiplayer.ServerSelectionList$OnlineServerEntry")
abstract class ServerEntryLogMixin {
    @ModifyArg(method = "uploadServerIcon", index = 1, at = @At(value = "INVOKE",
            target = "Lorg/slf4j/Logger;error(Ljava/lang/String;[Ljava/lang/Object;)V", remap = false))
    private Object[] p2pjoin$hideCode(Object[] args) {
        return LogSafe.textAt(args, 1);
    }
}
