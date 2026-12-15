package net.martipops.p2pjoin.mixin;

import net.minecraft.client.multiplayer.resolver.AddressCheck;
import net.minecraft.client.multiplayer.resolver.ServerNameResolver;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Join by code applies the same address checks (server blocklists) as Minecraft's own resolver. */
@Mixin(ServerNameResolver.class)
public interface ServerNameResolverAccessor {
    @Accessor("addressCheck")
    AddressCheck p2pjoin$addressCheck();
}
