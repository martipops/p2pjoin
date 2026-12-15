package net.martipops.p2pjoin.mixin;

import net.martipops.p2pjoin.core.LogSafe;
import java.util.Optional;
import net.martipops.p2pjoin.P2PJoin;
import net.martipops.p2pjoin.client.JoinTunnels;
import net.martipops.p2pjoin.core.CodeResolver;
import net.minecraft.client.multiplayer.resolver.AddressCheck;
import net.minecraft.client.multiplayer.resolver.ResolvedServerAddress;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.client.multiplayer.resolver.ServerNameResolver;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * A server address that is a join code resolves to the local end of a P2P tunnel. Both joining and
 * the server list ping resolve through here, on background threads, so blocking briefly is fine.
 * Minecraft's AddressCheck (blocklists) still applies: to every name of the server (typed,
 * canonical, endpoint id) before any helper starts, and to the resolved loopback address.
 */
@Mixin(ServerNameResolver.class)
public class ServerNameResolverMixin {
    @Shadow @Final private AddressCheck addressCheck;

    @Inject(method = "resolveAddress", at = @At("HEAD"), cancellable = true)
    private void p2pjoin$resolveCode(ServerAddress address, CallbackInfoReturnable<Optional<ResolvedServerAddress>> cir) {
        CodeResolver.Result r = CodeResolver.resolve(address.getHost(),
                //? if >=26.4 {
                /*name -> this.addressCheck.isAllowed(address.withHostAndPort(name, address.getPort())),
                *///?} else {
                name -> this.addressCheck.isAllowed(new ServerAddress(name, address.getPort())),
                //?}
                JoinTunnels::addressFor,
                local -> this.addressCheck.isAllowed(ResolvedServerAddress.from(local)));
        switch (r) {
            case CodeResolver.Result.NotACode n -> { }
            case CodeResolver.Result.Denied d -> {
                P2PJoin.LOG.warn("Join code not used: {}", LogSafe.text(d.why()));
                cir.setReturnValue(Optional.empty());
            }
            case CodeResolver.Result.Resolved ok -> cir.setReturnValue(Optional.of(ResolvedServerAddress.from(ok.address())));
        }
    }
}
