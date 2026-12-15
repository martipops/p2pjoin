package net.martipops.p2pjoin.core;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The one owner of client-side tunnels: one {@code connect} helper per join code.
 *
 * <ul>
 *   <li>At most {@code maxTunnels} helper processes exist at once, counting ones that are still
 *       shutting down: a tunnel taken out of use stays counted until its process has exited.
 *       Opening another closes the least recently used idle one and waits for it to exit; if none
 *       is idle, it is refused.</li>
 *   <li>"Idle" means the helper reports no local sockets (it counts them from accept, before
 *       dialing, and reports in order) and the address wasn't handed out in the last
 *       {@code handoutGraceNanos}, so a tunnel Minecraft is about to connect to isn't evicted.</li>
 *   <li>A tunnel with no open stream that hasn't been used for {@code idleNanos} is closed by
 *       {@link #sweep()} (a server-list ping alone keeps it for that long, no more).</li>
 *   <li>{@link #addressFor} waits for the helper's {@code listening} event, and fails at once if
 *       the helper reports a fatal error or exits first.</li>
 *   <li>A helper that exits is dropped from the pool, so the next use starts a fresh one.</li>
 * </ul>
 */
public final class TunnelPool {
    private static final Logger LOG = LoggerFactory.getLogger("p2pjoin");
    private static final byte[] LOOPBACK_V4 = {127, 0, 0, 1};

    /** What the pool needs from a running helper. */
    public interface Handle {
        boolean isAlive();

        void close();
    }

    @FunctionalInterface
    public interface Starter {
        Handle start(String code, Helper.Listener listener) throws IOException;
    }

    private final class Tunnel implements Helper.Listener {
        final String code;
        final CompletableFuture<Integer> port = new CompletableFuture<>();
        volatile Handle handle;
        volatile int activeStreams;
        volatile long lastUsed;
        /** Probes waiting for their socket's outcome, by the probe socket's local port. */
        final Map<Integer, CompletableFuture<String>> probes = new java.util.concurrent.ConcurrentHashMap<>();
        /** Written under the pool's lock; read without it by probes. */
        volatile boolean exited;

        Tunnel(String code) {
            this.code = code;
            this.lastUsed = clock.getAsLong();
        }

        @Override
        public void onEvent(HelperEvent e) {
            String who = JoinCode.shortId(code);
            switch (e) {
                case HelperEvent.Listening l -> port.complete(l.port());
                case HelperEvent.Streams s -> {
                    activeStreams = s.active();
                    lastUsed = clock.getAsLong();
                }
                case HelperEvent.Connected conn -> LOG.info("P2P connected to {} ({})", who, conn.path());
                case HelperEvent.Dial d -> {
                    CompletableFuture<String> waiting = probes.remove(d.port());
                    if (waiting != null) {
                        waiting.complete(d.ok() ? "" : d.message());
                    }
                }
                case HelperEvent.PathChange p -> LOG.info("P2P path to {} is now {}", who, p.path());
                case HelperEvent.Error err -> {
                    LOG.warn("P2P {}: {}", who, LogSafe.text(err.message()));
                    if (err.fatal()) {
                        port.completeExceptionally(new IOException(err.message()));
                    }
                }
                default -> { }
            }
        }

        @Override
        public void onExit(int exitCode, boolean requested) {
            port.completeExceptionally(new IOException("the P2P helper exited (code " + exitCode + ")"));
            String gone = "the P2P helper exited (code " + exitCode + ")";
            probes.values().forEach(f -> f.complete(gone));
            probes.clear();
            synchronized (TunnelPool.this) {
                exited = true;
                tunnels.remove(code, this);
                retiring.remove(this);
                TunnelPool.this.notifyAll();
            }
        }
    }

    private final Starter starter;
    private final int maxTunnels;
    private final long idleNanos;
    private final long startTimeoutMs;
    private final long handoutGraceNanos;
    private final LongSupplier clock;
    private final Map<String, Tunnel> tunnels = new HashMap<>();
    /** Taken out of use and told to stop, but not exited yet. Still counted against the cap. */
    private final Set<Tunnel> retiring = new HashSet<>();

    public TunnelPool(Starter starter, int maxTunnels, long idleNanos, long startTimeoutMs, long handoutGraceNanos,
            LongSupplier clock) {
        this.starter = starter;
        this.maxTunnels = maxTunnels;
        this.idleNanos = idleNanos;
        this.startTimeoutMs = startTimeoutMs;
        this.handoutGraceNanos = handoutGraceNanos;
        this.clock = clock;
    }

    /** The loopback address that tunnels to {@code code}, starting a helper if needed. Blocks briefly. */
    public InetSocketAddress addressFor(String code) throws IOException {
        Tunnel t = acquire(code);
        try {
            int port = t.port.get(startTimeoutMs, TimeUnit.MILLISECONDS);
            t.lastUsed = clock.getAsLong();
            // Not getLoopbackAddress(): NeoForge may prefer IPv6 and hand out ::1; the helper is on 127.0.0.1.
            return new InetSocketAddress(InetAddress.getByAddress(LOOPBACK_V4), port);
        } catch (TimeoutException e) {
            drop(t);
            throw new IOException("the P2P helper did not start in time");
        } catch (ExecutionException e) {
            drop(t);
            throw new IOException(e.getCause().getMessage(), e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted");
        }
    }

    /** How long to wait for the local port to accept the probe's socket. */
    private static final int PROBE_CONNECT_MS = 2_000;

    /**
     * Join by code, after {@link #addressFor} and Minecraft's address checks have passed for {@code local}:
     * have the tunnel reach the host now, so a failure can be explained on the join screen before Minecraft
     * connects. Opens one local socket from its own port, waits for the helper's outcome for exactly that
     * socket (reached the host and opened a stream, or why not: fresh dial, reused connection, redial or
     * backoff alike), and closes it. Minecraft's own connection then reuses the QUIC connection. Empty if
     * the host was reached and took the code, else the helper's message.
     */
    public java.util.Optional<String> probe(String code, InetSocketAddress local, long timeoutMs) {
        Tunnel t;
        synchronized (this) {
            t = tunnels.get(code);
        }
        if (t == null || !t.port.isDone() || t.port.isCompletedExceptionally() || t.port.getNow(-1) != local.getPort()) {
            return java.util.Optional.of("the P2P helper exited");
        }
        t.lastUsed = clock.getAsLong();
        try (java.net.Socket s = new java.net.Socket()) {
            s.bind(new InetSocketAddress(InetAddress.getByAddress(LOOPBACK_V4), 0));
            int from = s.getLocalPort();
            CompletableFuture<String> outcome = new CompletableFuture<>();
            t.probes.put(from, outcome);
            try {
                if (t.exited) {
                    return java.util.Optional.of("the P2P helper exited");
                }
                s.connect(local, PROBE_CONNECT_MS);
                String r = outcome.get(timeoutMs, TimeUnit.MILLISECONDS);
                return r.isEmpty() ? java.util.Optional.empty() : java.util.Optional.of(r);
            } finally {
                t.probes.remove(from);
            }
        } catch (TimeoutException e) {
            return java.util.Optional.of("timed out");
        } catch (IOException e) {
            return java.util.Optional.of(String.valueOf(e.getMessage()));
        } catch (ExecutionException e) {
            return java.util.Optional.of(String.valueOf(e.getCause().getMessage()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return java.util.Optional.of("interrupted");
        }
    }

    private synchronized Tunnel acquire(String code) throws IOException {
        // One loop, one deadline. On every pass (the first, and after every wake), look for this code
        // first: another caller may have started it while we waited, and then we share it, even at
        // the deadline. Only with no live helper for the code and room under the cap does a new one
        // start. The lock is held from that check to the insert.
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(startTimeoutMs);
        boolean triedEviction = false;
        while (true) {
            Tunnel t = tunnels.get(code);
            if (t != null && t.handle != null && t.handle.isAlive()) {
                t.lastUsed = clock.getAsLong();
                return t;
            }
            if (t != null) {
                tunnels.remove(code);
                retire(t);
            }
            if (tunnels.size() + retiring.size() < maxTunnels) {
                break;
            }
            if (!triedEviction) {
                triedEviction = true;
                if (!evictOneIdle() && retiring.isEmpty()) {
                    throw new IOException("too many P2P servers open at once (" + maxTunnels + ")");
                }
                continue;
            }
            long left = deadline - System.nanoTime();
            if (left <= 0) {
                throw new IOException("too many P2P servers open at once; an old one is still closing");
            }
            try {
                TimeUnit.NANOSECONDS.timedWait(this, left); // released while waiting; exits and starts wake us
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted");
            }
        }
        Tunnel fresh = new Tunnel(code);
        tunnels.put(code, fresh);
        try {
            fresh.handle = starter.start(code, fresh);
        } catch (IOException | RuntimeException e) {
            tunnels.remove(code);
            throw e instanceof IOException io ? io : new IOException(e);
        }
        notifyAll(); // callers waiting for this code can now share it
        return fresh;
    }

    private boolean evictOneIdle() {
        long now = clock.getAsLong();
        Tunnel victim = tunnels.values().stream()
                .filter(x -> x.activeStreams == 0 && now - x.lastUsed >= handoutGraceNanos)
                .min(Comparator.comparingLong(x -> x.lastUsed))
                .orElse(null);
        if (victim == null) {
            return false;
        }
        LOG.info("Closing the idle P2P tunnel to {} to make room", JoinCode.shortId(victim.code));
        tunnels.remove(victim.code);
        retire(victim);
        return true;
    }

    /** Guarded by this. Keep counting {@code t} until its helper has exited, and stop it. */
    private void retire(Tunnel t) {
        if (t.handle != null && !t.exited) {
            retiring.add(t);
        }
        closeQuietly(t);
    }

    private void drop(Tunnel t) {
        synchronized (this) {
            if (tunnels.remove(t.code, t)) {
                retire(t);
            }
        }
    }

    /** Close tunnels that have been idle too long. Call periodically. */
    public void sweep() {
        long now = clock.getAsLong();
        List<Tunnel> idle;
        synchronized (this) {
            idle = tunnels.values().stream()
                    .filter(t -> t.activeStreams == 0 && now - t.lastUsed >= idleNanos)
                    .toList();
            for (Tunnel t : idle) {
                LOG.info("Closing the idle P2P tunnel to {}", JoinCode.shortId(t.code));
                tunnels.remove(t.code);
                retire(t);
            }
        }
    }

    public synchronized void closeAll() {
        for (Tunnel t : List.copyOf(tunnels.values())) {
            tunnels.remove(t.code);
            retire(t);
        }
    }

    /** Tunnels in use. */
    public synchronized int size() {
        return tunnels.size();
    }

    /** Helpers told to stop that haven't exited yet. */
    public synchronized int retiringCount() {
        return retiring.size();
    }

    private static void closeQuietly(Tunnel t) {
        Handle h = t.handle;
        if (h != null) {
            // Close off the caller's thread: Helper.close() can wait several seconds.
            Thread.ofVirtual().name("p2pjoin-close").start(h::close);
        }
    }
}
