package net.martipops.p2pjoin.mixin;

import net.martipops.p2pjoin.core.LogSafe;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/**
 * "Failed to parse URL {input}" with the parse exception: a malformed address (a join code with a
 * bad port) is logged before any resolver runs, and Guava's message repeats the input.
 */
@Mixin(ServerAddress.class)
abstract class ServerAddressLogMixin {
    private static final String INFO2 = "Lorg/slf4j/Logger;info(Ljava/lang/String;Ljava/lang/Object;Ljava/lang/Object;)V";

    @ModifyArg(method = "parseString", index = 1, at = @At(value = "INVOKE", target = INFO2, remap = false))
    private static Object p2pjoin$hideCodeInInput(Object input) {
        return LogSafe.text(input);
    }

    @ModifyArg(method = "parseString", index = 2, at = @At(value = "INVOKE", target = INFO2, remap = false))
    private static Object p2pjoin$hideCodeInException(Object error) {
        return LogSafe.throwable(error);
    }
}
