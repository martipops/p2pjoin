package net.martipops.p2pjoin.core;

import static org.junit.jupiter.api.Assertions.*;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Join by code dials the host before Minecraft connects. Each probe's result is the helper's outcome for
 * that probe's own socket (by its port): never an older connection's state, never another probe's.
 */
class TunnelProbeTest {
    static final String CODE = TunnelPoolTest.code('b');
    ServerSocket local;
    final AtomicReference<Helper.Listener> listener = new AtomicReference<>();

    /** A fake helper on a real local port; {@code onAccept} gets each socket's port and plays its outcome. */
    TunnelPool pool(BiConsumer<Helper.Listener, Integer> onAccept) throws Exception {
        local = new ServerSocket(0, 8, InetAddress.getByAddress(new byte[] {127, 0, 0, 1}));
        Thread.ofVirtual().start(() -> {
            while (!local.isClosed()) {
                try {
                    Socket s = local.accept();
                    int from = s.getPort();
                    Thread.ofVirtual().start(() -> {
                        onAccept.accept(listener.get(), from);
                        try {
                            s.close();
                        } catch (Exception ignored) {
                        }
                    });
                } catch (Exception e) {
                    return;
                }
            }
        });
        return new TunnelPool((c, l) -> {
            listener.set(l);
            TunnelPoolTest.Fake f = new TunnelPoolTest.Fake(c, l);
            l.onEvent(new HelperEvent.Listening(local.getLocalPort()));
            return f;
        }, 4, Long.MAX_VALUE, 3000, 0, System::nanoTime);
    }

    Optional<String> probe(TunnelPool p, long timeoutMs) throws Exception {
        InetSocketAddress a = p.addressFor(CODE);
        return p.probe(CODE, a, timeoutMs);
    }

    @AfterEach
    void close() throws Exception {
        if (local != null) {
            local.close();
        }
    }

    @Test
    void reachedAndAdmitted() throws Exception {
        TunnelPool p = pool((l, port) -> l.onEvent(new HelperEvent.Dial(port, true, "")));
        assertEquals(Optional.empty(), probe(p, 3000));
    }

    @Test
    void theHelpersReasonComesBack() throws Exception {
        TunnelPool p = pool((l, port) -> l.onEvent(new HelperEvent.Dial(port, false, "the server refused the join code")));
        Optional<String> r = probe(p, 3000);
        assertEquals(Optional.of("the server refused the join code"), r);
        assertEquals("That code doesn't work any more.", JoinProblem.of(r.get()).what());
    }

    @Test
    void anEarlierSuccessDoesNotCountForALaterRedialThatFails() throws Exception {
        // First socket: up. Second: the connection went idle and the redial fails after a while.
        AtomicReference<Integer> n = new AtomicReference<>(0);
        TunnelPool p = pool((l, port) -> {
            int i = n.getAndUpdate(x -> x + 1);
            if (i == 0) {
                l.onEvent(new HelperEvent.Connected("direct"));
                l.onEvent(new HelperEvent.Dial(port, true, ""));
            } else {
                sleep(2_000); // longer than any "quiet means fine" grace
                l.onEvent(new HelperEvent.Dial(port, false, "timed out"));
            }
        });
        assertEquals(Optional.empty(), probe(p, 3000));
        assertEquals(Optional.of("timed out"), probe(p, 5000), "the redial's own failure, not the old success");
    }

    @Test
    void anotherSocketsOutcomeIsNotOurs() throws Exception {
        TunnelPool p = pool((l, port) -> {
            l.onEvent(new HelperEvent.Dial(port + 1, true, "")); // someone else's socket
            sleep(200);
            l.onEvent(new HelperEvent.Dial(port, false, "the connection to the server was lost"));
        });
        assertEquals(Optional.of("the connection to the server was lost"), probe(p, 3000));
    }

    @Test
    void twoProbesOfOneCodeEachGetTheirOwnResult() throws Exception {
        AtomicReference<Integer> n = new AtomicReference<>(0);
        TunnelPool p = pool((l, port) -> {
            int i = n.getAndUpdate(x -> x + 1);
            sleep(i == 0 ? 600 : 100);
            l.onEvent(new HelperEvent.Dial(port, i != 0, i == 0 ? "timed out" : ""));
        });
        InetSocketAddress a = p.addressFor(CODE);
        CompletableFuture<Optional<String>> first = CompletableFuture.supplyAsync(() -> p.probe(CODE, a, 3000));
        sleep(100);
        CompletableFuture<Optional<String>> second = CompletableFuture.supplyAsync(() -> p.probe(CODE, a, 3000));
        assertEquals(Optional.of("timed out"), first.get(), "not replaced by the later probe");
        assertEquals(Optional.empty(), second.get());
    }

    @Test
    void silenceIsATimeout() throws Exception {
        TunnelPool p = pool((l, port) -> { });
        assertEquals(Optional.of("timed out"), probe(p, 300));
    }

    @Test
    void aHelperThatExitsIsReported() throws Exception {
        TunnelPool p = pool((l, port) -> l.onExit(1, false));
        assertTrue(probe(p, 3000).orElseThrow().contains("exited"));
    }

    @Test
    void aStaleAddressIsNotProbed() throws Exception {
        TunnelPool p = pool((l, port) -> l.onEvent(new HelperEvent.Dial(port, true, "")));
        p.addressFor(CODE);
        assertTrue(p.probe(CODE, new InetSocketAddress("127.0.0.1", 1), 3000).orElseThrow().contains("exited"),
                "an address from an older helper of this code");
    }

    static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
