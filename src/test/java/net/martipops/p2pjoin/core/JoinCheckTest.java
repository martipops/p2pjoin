package net.martipops.p2pjoin.core;

import static org.junit.jupiter.api.Assertions.*;

import java.net.InetSocketAddress;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** Join by code applies Minecraft's address checks before any helper starts or the host is contacted. */
class JoinCheckTest {
    static final String CODE = TunnelPoolTest.code('b');
    final AtomicInteger started = new AtomicInteger();
    final AtomicInteger probed = new AtomicInteger();

    CodeResolver.Tunnels tunnels() {
        return c -> {
            started.incrementAndGet();
            return new InetSocketAddress("127.0.0.1", 40001);
        };
    }

    JoinCheck.Prober prober(Optional<String> result) {
        return (c, local) -> {
            probed.incrementAndGet();
            assertEquals(40001, local.getPort(), "the probe gets the checked address");
            return result;
        };
    }

    @Test
    void aBlockedServerStartsNothing() {
        JoinCheck.Outcome o = JoinCheck.run(CODE, name -> !name.equals(JoinCode.id(CODE)), tunnels(), a -> true, prober(Optional.empty()));
        assertInstanceOf(JoinCheck.Outcome.Blocked.class, o);
        assertEquals(0, started.get(), "no helper for a blocked server");
        assertEquals(0, probed.get());
    }

    @Test
    void aBlockedTunnelAddressIsNotProbed() {
        JoinCheck.Outcome o = JoinCheck.run(CODE, name -> true, tunnels(), a -> false, prober(Optional.empty()));
        assertInstanceOf(JoinCheck.Outcome.Blocked.class, o);
        assertEquals(0, probed.get(), "the host is never contacted");
    }

    @Test
    void allowedIsProbedAndReportsTheReason() {
        assertInstanceOf(JoinCheck.Outcome.Reached.class,
                JoinCheck.run(CODE, n -> true, tunnels(), a -> true, prober(Optional.empty())));
        JoinCheck.Outcome o = JoinCheck.run(CODE, n -> true, tunnels(), a -> true, prober(Optional.of("timed out")));
        assertEquals(new JoinCheck.Outcome.Failed("timed out"), o);
        assertEquals(2, probed.get());
    }

    @Test
    void aHelperThatCantStartIsAFailureNotABlock() {
        JoinCheck.Outcome o = JoinCheck.run(CODE, n -> true, c -> {
            throw new java.io.IOException("the P2P helper did not start in time");
        }, a -> true, prober(Optional.empty()));
        assertEquals(new JoinCheck.Outcome.Failed("the P2P helper did not start in time"), o);
        assertEquals(0, probed.get());
    }
}
