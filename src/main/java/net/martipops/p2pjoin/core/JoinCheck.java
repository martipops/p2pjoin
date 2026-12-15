package net.martipops.p2pjoin.core;

import java.net.InetSocketAddress;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * Join by code's check before Minecraft connects, in the same order as joining by address: Minecraft's
 * address checks on every name of the server first (a denied server never starts a helper), then the
 * tunnel's local address, and only then does the probe reach the host.
 */
public final class JoinCheck {
    /** Reach the host through the tunnel at {@code local}: empty if it took the code, else why not. */
    @FunctionalInterface
    public interface Prober {
        Optional<String> probe(String code, InetSocketAddress local);
    }

    public sealed interface Outcome {
        record Reached() implements Outcome {}
        /** Minecraft's address checks (a server blocklist) don't allow this server. */
        record Blocked() implements Outcome {}
        /** The helper's reason, for {@link JoinProblem#of(String)}. */
        record Failed(String message) implements Outcome {}
    }

    private JoinCheck() {}

    public static Outcome run(String code, Predicate<String> namesAllowed, CodeResolver.Tunnels tunnels,
            Predicate<InetSocketAddress> localAllowed, Prober prober) {
        return switch (CodeResolver.resolve(code, namesAllowed, tunnels, localAllowed)) {
            case CodeResolver.Result.NotACode n -> new Outcome.Failed("not a join code");
            case CodeResolver.Result.Denied d -> d.byPolicy() ? new Outcome.Blocked() : new Outcome.Failed(d.why());
            case CodeResolver.Result.Resolved ok -> prober.probe(code, ok.address())
                    .<Outcome>map(Outcome.Failed::new).orElseGet(Outcome.Reached::new);
        };
    }
}
