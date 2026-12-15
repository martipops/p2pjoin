package net.martipops.p2pjoin.core;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/** P2: client tunnels are bounded, swept when idle, and fail fast when a helper dies. */
class TunnelPoolTest {
    static String code(char c) {
        return String.valueOf(c).repeat(52) + "." + "a".repeat(24);
    }

    static final class Fake implements TunnelPool.Handle {
        final String code;
        final Helper.Listener listener;
        volatile boolean alive = true;
        volatile boolean closed;
        /** Like the real helper: exits (and reports it) some time after close. */
        volatile boolean exitsOnClose = true;

        Fake(String code, Helper.Listener listener) {
            this.code = code;
            this.listener = listener;
        }

        @Override
        public boolean isAlive() {
            return alive;
        }

        @Override
        public void close() {
            closed = true;
            if (exitsOnClose && alive) {
                alive = false;
                listener.onExit(0, true);
            }
        }

        /** The pool closes off-thread; wait briefly for it. */
        boolean closedSoon() throws InterruptedException {
            for (int i = 0; i < 100 && !closed; i++) {
                Thread.sleep(10);
            }
            return closed;
        }
    }

    final AtomicLong now = new AtomicLong(0);
    final List<Fake> started = new ArrayList<>();
    /** What each new fake does right away: "listen", "exit", "fatal" or "nothing". */
    String behaviour = "listen";

    TunnelPool pool(int max) {
        return new TunnelPool((c, l) -> {
            Fake f = new Fake(c, l);
            started.add(f);
            switch (behaviour) {
                case "listen" -> l.onEvent(new HelperEvent.Listening(40000 + started.size()));
                case "exit" -> l.onExit(1, false);
                case "fatal" -> l.onEvent(new HelperEvent.Error(true, "bad code"));
                default -> { }
            }
            return f;
        }, max, 100, 3000, 5, now::get);
    }

    @Test
    void reusesOneHelperPerCode() throws IOException {
        TunnelPool p = pool(4);
        assertEquals(40001, p.addressFor(code('b')).getPort());
        assertEquals("127.0.0.1", p.addressFor(code('b')).getAddress().getHostAddress());
        assertEquals(1, started.size());
    }

    @Test
    void failsFastWhenTheHelperExitsBeforeListening() {
        behaviour = "exit";
        TunnelPool p = pool(4);
        long t = System.nanoTime();
        assertThrows(IOException.class, () -> p.addressFor(code('b')));
        assertTrue(System.nanoTime() - t < 1_000_000_000L, "no wait for the start timeout");
        assertEquals(0, p.size());
    }

    @Test
    void failsFastOnAFatalError() {
        behaviour = "fatal";
        TunnelPool p = pool(4);
        IOException e = assertThrows(IOException.class, () -> p.addressFor(code('b')));
        assertEquals("bad code", e.getMessage());
        assertEquals(0, p.size());
    }

    @Test
    void capEvictsTheLeastRecentlyUsedIdleTunnel() throws Exception {
        TunnelPool p = pool(2);
        p.addressFor(code('b'));
        now.set(10);
        p.addressFor(code('c'));
        now.set(20);
        p.addressFor(code('d'));
        assertEquals(2, p.size());
        assertTrue(started.get(0).closedSoon(), "b was least recently used");
        assertFalse(started.get(1).closed);
    }

    @Test
    @org.junit.jupiter.api.Timeout(20)
    void capRefusesWhenEveryTunnelIsBusy() throws IOException {
        TunnelPool p = pool(1);
        p.addressFor(code('b'));
        started.get(0).listener.onEvent(new HelperEvent.Streams(1));
        IOException e = assertThrows(IOException.class, () -> p.addressFor(code('c')));
        assertTrue(e.getMessage().contains("too many"));
        assertFalse(started.get(0).closed);
    }

    @Test
    void sweepClosesOnlyIdleTunnels() throws Exception {
        TunnelPool p = pool(4);
        p.addressFor(code('b'));
        p.addressFor(code('c'));
        started.get(1).listener.onEvent(new HelperEvent.Streams(1)); // c is in use
        now.set(50);
        p.sweep();
        assertEquals(2, p.size(), "not idle long enough yet");
        now.set(200);
        p.sweep();
        assertEquals(1, p.size());
        assertTrue(started.get(0).closedSoon());
        assertFalse(started.get(1).closed);
    }

    @Test
    @org.junit.jupiter.api.Timeout(20)
    void anEvictedHelperCountsUntilItExits() throws Exception {
        TunnelPool p = new TunnelPool((c, l) -> {
            Fake f = new Fake(c, l);
            f.exitsOnClose = false; // stubborn: told to stop, still running
            started.add(f);
            l.onEvent(new HelperEvent.Listening(40000 + started.size()));
            return f;
        }, 1, 100, 300, 5, now::get);
        p.addressFor(code('b'));
        now.set(10);
        long t = System.nanoTime();
        IOException e = assertThrows(IOException.class, () -> p.addressFor(code('c')));
        assertTrue(e.getMessage().contains("still closing"), e.getMessage());
        assertTrue(System.nanoTime() - t >= 250_000_000L, "waited for the old helper to exit");
        assertEquals(1, started.size(), "no second process while the first is alive");
        assertEquals(1, p.retiringCount());

        // Once it exits, a new tunnel may start; the waiting caller is woken by the exit.
        Thread exitLater = new Thread(() -> {
            try {
                Thread.sleep(100);
            } catch (InterruptedException ignored) {
            }
            Fake old = started.get(0);
            old.alive = false;
            old.listener.onExit(137, true);
        });
        exitLater.start();
        assertEquals(40002, p.addressFor(code('c')).getPort());
        assertEquals(0, p.retiringCount());
    }

    @Test
    @org.junit.jupiter.api.Timeout(20)
    void aTunnelJustHandedOutIsNotEvicted() throws IOException {
        TunnelPool p = pool(1);
        p.addressFor(code('b')); // at t=0; Minecraft hasn't connected yet, so 0 sockets
        now.set(3); // inside the 5 ns grace
        IOException e = assertThrows(IOException.class, () -> p.addressFor(code('c')));
        assertTrue(e.getMessage().contains("too many"));
        assertFalse(started.get(0).closed);
    }

    @Test
    void anExitedHelperIsReplacedOnNextUse() throws IOException {
        TunnelPool p = pool(4);
        p.addressFor(code('b'));
        Fake first = started.get(0);
        first.alive = false;
        first.listener.onExit(0, false);
        assertEquals(0, p.size());
        assertEquals(40002, p.addressFor(code('b')).getPort());
        assertEquals(2, started.size());
    }

    @Test
    @org.junit.jupiter.api.Timeout(20)
    void concurrentWaitersForOneCodeStartOneHelper() throws Exception {
        // Two slots, both taken by stubborn helpers (they don't exit when closed). Two callers want
        // the same new code; both must wait. When both old helpers exit at once, two slots open:
        // still only one helper may start for that code.
        java.util.Map<String, java.util.concurrent.atomic.AtomicInteger> starts = new java.util.concurrent.ConcurrentHashMap<>();
        TunnelPool p = new TunnelPool((c, l) -> {
            Fake f = new Fake(c, l);
            f.exitsOnClose = false;
            synchronized (started) {
                started.add(f);
            }
            starts.computeIfAbsent(c, k -> new java.util.concurrent.atomic.AtomicInteger()).incrementAndGet();
            l.onEvent(new HelperEvent.Listening(41000 + starts.get(c).get()));
            return f;
        }, 2, 100, 5000, 5, now::get);
        p.addressFor(code('b'));
        p.addressFor(code('d'));
        now.set(10);
        java.util.concurrent.CountDownLatch go = new java.util.concurrent.CountDownLatch(1);
        java.util.List<Thread> waiters = new java.util.ArrayList<>();
        java.util.List<Object> results = new java.util.concurrent.CopyOnWriteArrayList<>();
        for (int i = 0; i < 2; i++) {
            Thread t = new Thread(() -> {
                try {
                    go.await();
                    results.add(p.addressFor(code('c')).getPort());
                } catch (Exception e) {
                    results.add(e);
                }
            });
            t.start();
            waiters.add(t);
        }
        go.countDown();
        // Wait until both old helpers have been told to stop, i.e. both waiters are waiting.
        for (int i = 0; i < 200 && p.retiringCount() < 2; i++) {
            Thread.sleep(10);
        }
        assertEquals(2, p.retiringCount(), "both idle helpers retired, still running");
        Thread.sleep(100);
        // Copy under the list's lock, report exits outside it (the starter takes that lock while
        // holding the pool's; doing both here in the other order could deadlock).
        List<Fake> old;
        synchronized (started) {
            old = List.copyOf(started.subList(0, 2));
        }
        for (Fake f : old) {
            f.alive = false;
            f.listener.onExit(0, true);
        }
        for (Thread t : waiters) {
            t.join(10_000);
        }
        assertEquals(1, starts.get(code('c')).get(), "one helper for one code: " + results);
        assertEquals(List.of(41001, 41001), results, "both callers share it");
        assertEquals(1, p.size());
    }

    @Test
    @org.junit.jupiter.api.Timeout(20)
    void aWaiterSharesTheHelperAnotherWaiterStartedInTheOnlySlot() throws Exception {
        // One slot, held by a stubborn idle helper. Two callers want code c. When the old helper
        // exits, one starts c in the only slot; the other must share it, not time out.
        java.util.concurrent.atomic.AtomicInteger cStarts = new java.util.concurrent.atomic.AtomicInteger();
        List<Fake> made = new java.util.concurrent.CopyOnWriteArrayList<>();
        TunnelPool p = new TunnelPool((c, l) -> {
            Fake f = new Fake(c, l);
            f.exitsOnClose = false;
            made.add(f);
            if (c.equals(code('c'))) {
                cStarts.incrementAndGet();
            }
            l.onEvent(new HelperEvent.Listening(42000 + made.size()));
            return f;
        }, 1, 100, 3000, 5, now::get);
        p.addressFor(code('b'));
        now.set(10);
        List<Object> results = new java.util.concurrent.CopyOnWriteArrayList<>();
        List<Thread> waiters = new java.util.ArrayList<>();
        for (int i = 0; i < 2; i++) {
            Thread t = new Thread(() -> {
                try {
                    results.add(p.addressFor(code('c')).getPort());
                } catch (Exception e) {
                    results.add(e.toString());
                }
            });
            t.start();
            waiters.add(t);
        }
        for (int i = 0; i < 200 && p.retiringCount() < 1; i++) {
            Thread.sleep(10);
        }
        Thread.sleep(150); // both are waiting now
        Fake b = made.get(0);
        b.alive = false;
        b.listener.onExit(0, true);
        for (Thread t : waiters) {
            t.join(10_000);
        }
        assertEquals(1, cStarts.get(), "one helper for c");
        assertEquals(List.of(42002, 42002), results, "the second waiter shares it instead of timing out");
    }
}
