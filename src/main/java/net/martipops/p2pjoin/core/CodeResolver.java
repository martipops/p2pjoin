package net.martipops.p2pjoin.core;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * Resolves a join code typed as a server address, keeping Minecraft's own address checks.
 *
 * <p>Order matters: every name for the server ({@link JoinCode#policyNames}: as typed, canonical,
 * with ".p2p", and the endpoint id alone, which survives token rotation) goes through the
 * blocklist check first, so a denied server never starts a helper. The loopback address it resolves
 * to is then checked too, as Minecraft does for every resolved address.
 *
 * <p>Scope: blocklists apply to these names. The remote IPs iroh discovers and connects to are not
 * Minecraft addresses and are not checked against IP-based blocklists.
 */
public final class CodeResolver {
    @FunctionalInterface
    public interface Tunnels {
        InetSocketAddress addressFor(String code) throws IOException;
    }

    public sealed interface Result {
        /** Not a join code: let Minecraft resolve it normally. */
        record NotACode() implements Result {}
        /** A code, but denied or unreachable: resolution fails ("unknown host"). {@code byPolicy}: an address check said no. */
        record Denied(String why, boolean byPolicy) implements Result {
            public Denied(String why) {
                this(why, false);
            }
        }
        record Resolved(InetSocketAddress address) implements Result {}
    }

    private CodeResolver() {}

    public static Result resolve(String host, Predicate<String> inputAllowed, Tunnels tunnels,
            Predicate<InetSocketAddress> resolvedAllowed) {
        String code = JoinCode.parse(host);
        if (code == null) {
            return new Result.NotACode();
        }
        for (String name : JoinCode.policyNames(host, code)) {
            if (!inputAllowed.test(name)) {
                return new Result.Denied("blocked by an address check", true);
            }
        }
        InetSocketAddress local;
        try {
            local = tunnels.addressFor(code);
        } catch (IOException e) {
            return new Result.Denied(e.getMessage());
        }
        if (!resolvedAllowed.test(local)) {
            return new Result.Denied("the tunnel address is blocked by an address check", true);
        }
        return new Result.Resolved(local);
    }

    public static Optional<InetSocketAddress> asOptional(Result r) {
        return r instanceof Result.Resolved ok ? Optional.of(ok.address()) : Optional.empty();
    }
}
