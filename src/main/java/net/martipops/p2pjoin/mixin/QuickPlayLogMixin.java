package net.martipops.p2pjoin.mixin;

import java.lang.reflect.Field;
import net.martipops.p2pjoin.core.JoinCode;
import net.minecraft.client.quickplay.QuickPlayLog;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The Quick Play log (a launcher's "recently played" file) never gets a join code: it records the server
 * address of every multiplayer join, which for a code is the whole secret. Such a join is left out of the
 * log: the entry is cleared, not left pointing at the previous world.
 *
 * <p>The entry's record type is package-private, so the field is cleared by name (the game is unobfuscated
 * from 26.1, so the name is stable; VanillaLogSitesTest pins it on every version). If that ever fails, the
 * entry is still never set to the code, since setWorldData is cancelled first.
 */
@Mixin(QuickPlayLog.class)
public class QuickPlayLogMixin {
    @Inject(method = "setWorldData", at = @At("HEAD"), cancellable = true)
    private void p2pjoin$noCodes(QuickPlayLog.Type type, String id, String name, CallbackInfo ci) {
        if (JoinCode.findIn(id) == null && JoinCode.findIn(name) == null) {
            return;
        }
        ci.cancel();
        try {
            Field f = QuickPlayLog.class.getDeclaredField("worldData");
            f.setAccessible(true);
            f.set(this, null);
        } catch (ReflectiveOperationException | RuntimeException e) {
            // the code still isn't recorded; only an older entry may stay
        }
    }
}
