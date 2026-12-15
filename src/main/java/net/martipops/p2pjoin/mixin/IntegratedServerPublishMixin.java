package net.martipops.p2pjoin.mixin;

import net.martipops.p2pjoin.core.LogSafe;
import java.io.IOException;
import net.martipops.p2pjoin.P2PJoin;
import net.martipops.p2pjoin.client.OpenToP2P;
import net.minecraft.client.Minecraft;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * When the pause screen's Open to P2P publishes a world, it is published here instead of by vanilla:
 * the same steps as {@code IntegratedServer.publishServer}, except that the listener is bound to
 * 127.0.0.1 and no LAN pinger is built (its constructor opens a wildcard UDP socket that nothing would
 * close). {@code lanPinger} stays null, which vanilla's stop path already handles. The helper reaches
 * the world on loopback, and nobody on the LAN can join without the code. Open to LAN, and any other
 * caller, runs vanilla's method unchanged.
 */
@Mixin(IntegratedServer.class)
abstract class IntegratedServerPublishMixin {
    @Shadow @Final private Minecraft minecraft;
    @Shadow private int publishedPort;
    //? if >=26.3 {
    /*@Shadow private void setMultiplayerScope(net.minecraft.server.MinecraftServer.MultiplayerScope scope) {}

    /^*
     * 26.3+: the three-argument publishServer sets guest command access (which refreshes permissions) and
     * calls this one, which only listens, builds the LAN pinger and sets the scope.
     ^/
    @Inject(method = "publishServer(Lnet/minecraft/server/MinecraftServer$MultiplayerScope;I)Z", at = @At("HEAD"),
            cancellable = true)
    private void p2pjoin$publishOnLoopbackOnly(net.minecraft.server.MinecraftServer.MultiplayerScope scope, int port,
            CallbackInfoReturnable<Boolean> cir) {
        if (!OpenToP2P.loopbackPublish()) {
            return;
        }
        IntegratedServer self = (IntegratedServer) (Object) this;
        if (scope == net.minecraft.server.MinecraftServer.MultiplayerScope.OFF || self.isPublished()) {
            cir.setReturnValue(false);
            return;
        }
        try {
            minecraft.prepareForMultiplayer();
            minecraft.getConnection().prepareKeyPair();
            self.getConnection().startTcpServerListener(OpenToP2P.LOOPBACK_V4, port);
        } catch (IOException e) {
            P2PJoin.LOG.warn("P2P: could not listen on 127.0.0.1:{}: {}", port, LogSafe.text(e.getMessage()));
            cir.setReturnValue(false);
            return;
        }
        publishedPort = port;
        setMultiplayerScope(scope);
        cir.setReturnValue(true);
    }
    *///?} else {
    @Shadow private @Nullable GameType publishedGameType;

    @Inject(method = "publishServer", at = @At("HEAD"), cancellable = true)
    private void p2pjoin$publishOnLoopbackOnly(@Nullable GameType gameMode, boolean allowCommands, int port,
            CallbackInfoReturnable<Boolean> cir) {
        if (!OpenToP2P.loopbackPublish()) {
            return;
        }
        IntegratedServer self = (IntegratedServer) (Object) this;
        try {
            minecraft.prepareForMultiplayer();
            minecraft.getConnection().prepareKeyPair();
            self.getConnection().startTcpServerListener(OpenToP2P.LOOPBACK_V4, port);
        } catch (IOException e) {
            P2PJoin.LOG.warn("P2P: could not listen on 127.0.0.1:{}: {}", port, LogSafe.text(e.getMessage()));
            cir.setReturnValue(false);
            return;
        }
        publishedPort = port;
        publishedGameType = gameMode;
        self.getPlayerList().setAllowCommandsForAllPlayers(allowCommands);
        minecraft.player.setPermissions(self.getProfilePermissions(minecraft.player.nameAndId()));
        minecraft.player.refreshChatAbilities();
        for (ServerPlayer player : self.getPlayerList().getPlayers()) {
            self.getCommands().sendCommands(player);
        }
        cir.setReturnValue(true);
    }
    //?}
}
