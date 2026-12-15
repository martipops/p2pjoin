package net.martipops.p2pjoin.client;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import net.martipops.p2pjoin.Config;
import net.martipops.p2pjoin.core.Helper;
import net.martipops.p2pjoin.core.JoinCode;
import net.martipops.p2pjoin.core.NativeStore;
import net.martipops.p2pjoin.core.TunnelPool;

/** Client side: the game-wide {@link TunnelPool} of {@code connect} helpers, swept for idle ones. */
public final class JoinTunnels {
    private static final int MAX_TUNNELS = 4;
    private static final long IDLE_MINUTES = 2;
    private static final long START_TIMEOUT_MS = 10_000;
    private static final long SWEEP_SECONDS = 15;
    /** Minecraft connects right after resolving; don't evict a tunnel inside this window. */
    private static final long HANDOUT_GRACE_SECONDS = 15;

    private static final NativeStore STORE = NativeStore.forThisJar();
    private static final TunnelPool POOL = new TunnelPool(JoinTunnels::start, MAX_TUNNELS,
            TimeUnit.MINUTES.toNanos(IDLE_MINUTES), START_TIMEOUT_MS, TimeUnit.SECONDS.toNanos(HANDOUT_GRACE_SECONDS),
            System::nanoTime);

    static {
        ScheduledExecutorService sweeper = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "p2pjoin-sweeper");
            t.setDaemon(true);
            return t;
        });
        sweeper.scheduleWithFixedDelay(POOL::sweep, SWEEP_SECONDS, SWEEP_SECONDS, TimeUnit.SECONDS);
    }

    private JoinTunnels() {}

    public static InetSocketAddress addressFor(String code) throws IOException {
        return POOL.addressFor(code);
    }

    /** Finding the host and checking the code: discovery plus a hole punch or relay, so allow a while. */
    private static final long PROBE_TIMEOUT_MS = 20_000;

    /**
     * Join by code: reach the host now through the tunnel at {@code local} (blocks), after the address
     * checks. Empty if it took the code, else the helper's reason.
     */
    public static java.util.Optional<String> probe(String code, InetSocketAddress local) {
        return POOL.probe(code, local, PROBE_TIMEOUT_MS);
    }

    private static TunnelPool.Handle start(String code, Helper.Listener listener) throws IOException {
        // "-": the code goes over the helper's stdin, so it never appears in the process list.
        List<String> args = new ArrayList<>(List.of("connect", "-", "--listen", "127.0.0.1:0"));
        String relay = Config.RELAY_URL.get();
        if (!relay.isBlank()) {
            args.add("--relay");
            args.add(relay);
        }
        return Helper.start(STORE, "join-" + JoinCode.shortId(code), args, code, listener);
    }
}
