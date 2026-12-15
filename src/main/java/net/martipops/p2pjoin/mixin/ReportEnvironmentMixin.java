package net.martipops.p2pjoin.mixin;

import net.martipops.p2pjoin.core.JoinCode;
import net.minecraft.client.multiplayer.chat.report.ReportEnvironment;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * A player report (sent to Mojang) names the server by its address. For a join code that is the secret:
 * the report gets the redacted form instead (the id's first 8 characters, which still identify the server).
 */
@Mixin(ReportEnvironment.class)
public class ReportEnvironmentMixin {
    @ModifyVariable(method = "thirdParty", at = @At("HEAD"), argsOnly = true)
    private static String p2pjoin$redact(String ip) {
        return ip == null || JoinCode.findIn(ip) == null ? ip : JoinCode.redact(JoinCode.findIn(ip));
    }
}
