package net.martipops.p2pjoin.client;

import java.net.InetSocketAddress;
import java.util.function.Predicate;
import net.minecraft.client.multiplayer.resolver.AddressCheck;
import net.minecraft.client.multiplayer.resolver.ResolvedServerAddress;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.client.multiplayer.resolver.ServerNameResolver;

/**
 * Minecraft's address checks (server blocklists), as its resolver applies them: one place for the resolver
 * mixin and for Join by code, so both check the same names in the same way before any helper starts.
 */
public final class AddressPolicy {
    private AddressPolicy() {}

    /** The check Minecraft's own resolver uses. */
    public static AddressCheck check() {
        return ((net.martipops.p2pjoin.mixin.ServerNameResolverAccessor) ServerNameResolver.DEFAULT).p2pjoin$addressCheck();
    }

    /** Each name of the server, checked as an address with the port (and, from 26.4, the query properties) typed. */
    public static Predicate<String> names(AddressCheck check, ServerAddress typed) {
        //? if >=26.4 {
        /*return name -> check.isAllowed(typed.withHostAndPort(name, typed.getPort()));
        *///?} else {
        return name -> check.isAllowed(new ServerAddress(name, typed.getPort()));
        //?}
    }

    /** The tunnel's local end, checked like any resolved address. */
    public static Predicate<InetSocketAddress> local(AddressCheck check) {
        return local -> check.isAllowed(ResolvedServerAddress.from(local));
    }
}
