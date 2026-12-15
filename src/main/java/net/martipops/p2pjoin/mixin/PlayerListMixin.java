package net.martipops.p2pjoin.mixin;

import net.martipops.p2pjoin.server.HostTunnel;
import net.minecraft.network.Connection;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Who came in by code: a player's connection arrives from the 127.0.0.1 port the helper reported for
 * its peer, so the host's P2P screen and the console can name them and say how they're connected.
 */
@Mixin(PlayerList.class)
public class PlayerListMixin {
    @Shadow @Final private MinecraftServer server;

    @Inject(method = "placeNewPlayer", at = @At("TAIL"))
    private void p2pjoin$joined(Connection connection, ServerPlayer player, CommonListenerCookie cookie, CallbackInfo ci) {
        HostTunnel.playerJoined(this.server, connection.getRemoteAddress(), player.getName().getString());
    }

    @Inject(method = "remove", at = @At("HEAD"))
    private void p2pjoin$left(ServerPlayer player, CallbackInfo ci) {
        HostTunnel.playerLeft(this.server, player.getName().getString());
    }
}
