package net.martipops.p2pjoin.mixin;

import net.martipops.p2pjoin.core.JoinCode;
import net.minecraft.client.Options;
import net.minecraft.client.gui.screens.DirectJoinServerScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Direct Connection remembers the last address in options.txt ({@code lastServer}). A join code is not
 * remembered: it would sit there in plain text after the game closes.
 */
@Mixin(DirectJoinServerScreen.class)
public class DirectJoinServerScreenMixin {
    @Redirect(method = "removed", at = @At(value = "FIELD", target = "Lnet/minecraft/client/Options;lastMpIp:Ljava/lang/String;",
            opcode = org.objectweb.asm.Opcodes.PUTFIELD))
    private void p2pjoin$forgetCodes(Options options, String typed) {
        options.lastMpIp = JoinCode.findIn(typed) != null ? "" : typed;
    }
}
