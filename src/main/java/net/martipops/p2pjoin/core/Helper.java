package net.martipops.p2pjoin.core;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * One running p2pjoin-helper process (the Rust iroh tunnel bundled in the jar).
 *
 * <ul>
 *   <li>The executable is re-verified against the jar's manifest right before every start.</li>
 *   <li>stdout carries one JSON event per line, read with a size cap and parsed strictly
 *       ({@link HelperEvent}). The listener gets every event, then exactly one {@code onExit}.
 *       Bad output before the first valid event means the helper is broken: it is reported as a
 *       fatal error and stopped. Later bad lines are skipped. Their text is never logged (it could
 *       hold a join code).</li>
 *   <li>A secret (the join code) is passed as the first line of stdin, never as an argument, so
 *       it doesn't show in process lists.</li>
 *   <li>If stdout is lost while the process lives on, it is stopped and reported as an
 *       <em>unrequested</em> exit, not as an operator stop.</li>
 *   <li>The helper quits when its stdin closes, so it never outlives this JVM. One JVM shutdown
 *       hook closes all live helpers.</li>
 *   <li>{@link #close()}: close stdin, wait; then SIGTERM, wait; then kill, and wait for the exit.</li>
 * </ul>
 */
public final class Helper implements AutoCloseable, TunnelPool.Handle {
    private static final Logger LOG = LoggerFactory.getLogger("p2pjoin");
    /** Waits in {@link #close()}: after closing stdin, after SIGTERM, after a kill. */
    private static final long STDIN_GRACE_MS = 4000;
    private static final long TERM_GRACE_MS = 2000;
    private static final long KILL_WAIT_MS = 5000;
    private static final int MAX_EVENT_LINE = 16 * 1024;
    private static final int MAX_LOG_LINE = 4 * 1024;
    private static final int LOGGED_BAD_LINES = 5;
    /** A JVM-level trust decision for development: run this file instead of the bundled helper, unverified. */
    public static final String DEV_OVERRIDE_PROPERTY = "p2pjoin.helper";

    private static final Set<Helper> LIVE = ConcurrentHashMap.newKeySet();

    static {
        Runtime.getRuntime().addShutdownHook(new Thread(Helper::closeAll, "p2pjoin-shutdown"));
    }

    public interface Listener {
        void onEvent(HelperEvent event);

        /** Called once, after the last event. {@code requested} is true if we asked it to stop. */
        void onExit(int exitCode, boolean requested);
    }

    private final Process process;
    private final String name;
    private volatile boolean closing;

    private Helper(Process process, String name) {
        this.process = process;
        this.name = name;
    }

    /** Start the helper with these arguments. */
    public static Helper start(NativeStore store, String name, List<String> args, Listener listener) throws IOException {
        return start(store, name, args, null, listener);
    }

    /**
     * Start the helper with these arguments, writing {@code stdinSecret} (if not null) as the first
     * line of its stdin.
     */
    public static Helper start(NativeStore store, String name, List<String> args, String stdinSecret, Listener listener)
            throws IOException {
        Process p;
        // The verified file stays open (and on Windows locked against writes, deletes and renames of
        // it and its folders) until the process has started from it.
        try (NativeStore.Verified exe = executable(store)) {
            List<String> cmd = new ArrayList<>();
            cmd.add(exe.path().toString());
            cmd.addAll(args);
            cmd.add("--exit-on-stdin-eof");
            ProcessBuilder pb = new ProcessBuilder(cmd);
            // Run in the helper's own verified folder, so the working directory (searched for DLLs
            // on Windows) is that folder too, not the game folder.
            if (exe.path().getParent() != null) {
                pb.directory(exe.path().getParent().toFile());
            }
            pb.environment().putIfAbsent("RUST_LOG", "p2pjoin_helper=info,iroh=warn");
            p = pb.start();
        }
        if (stdinSecret != null) {
            try {
                OutputStream in = p.getOutputStream();
                in.write((stdinSecret + "\n").getBytes(StandardCharsets.UTF_8));
                in.flush();
            } catch (IOException e) {
                p.destroyForcibly();
                throw new IOException("could not hand the join code to the helper", e);
            }
        }
        Helper h = new Helper(p, name);
        LIVE.add(h);
        Thread out = new Thread(() -> h.readEvents(listener), "p2pjoin-" + name + "-events");
        out.setDaemon(true);
        out.start();
        Thread err = new Thread(h::readLogs, "p2pjoin-" + name + "-log");
        err.setDaemon(true);
        err.start();
        return h;
    }

    private static NativeStore.Verified executable(NativeStore store) throws IOException {
        String override = System.getProperty(DEV_OVERRIDE_PROPERTY);
        if (override != null && !override.isBlank()) {
            LOG.warn("Using the helper at {} from -D{}, without verification", override, DEV_OVERRIDE_PROPERTY);
            // Absolute now: the child runs in the executable's folder, so a relative path would break.
            return NativeStore.Verified.unverified(Path.of(override).toAbsolutePath());
        }
        return store.verifiedExecutable();
    }

    public boolean isAlive() {
        return process.isAlive();
    }

    long pid() {
        return process.pid();
    }

    public String name() {
        return name;
    }

    private void readEvents(Listener listener) {
        int bad = 0;
        boolean sawValid = false;
        BoundedLines lines = new BoundedLines(new BufferedInputStream(process.getInputStream()), MAX_EVENT_LINE);
        try {
            BoundedLines.Line line;
            while ((line = lines.next()) != null) {
                HelperEvent event;
                try {
                    if (line.truncated()) {
                        throw new HelperEvent.Invalid("an over-long line");
                    }
                    event = HelperEvent.parse(line.text());
                } catch (HelperEvent.Invalid e) {
                    bad = complain(bad, e.getMessage(), line.text().length());
                    if (!sawValid) {
                        deliver(listener, new HelperEvent.Error(true, "the helper sent output it shouldn't (" + e.getMessage() + ")"));
                        LOG.error("[{}] helper sent bad output before it was ready; stopping it", name);
                        stopProcess();
                        break;
                    }
                    continue;
                }
                sawValid = true;
                deliver(listener, event);
            }
        } catch (IOException e) {
            LOG.warn("[{}] lost the helper's output: {}", name, LogSafe.text(e));
        }
        int code;
        try {
            if (!process.waitFor(KILL_WAIT_MS, TimeUnit.MILLISECONDS)) {
                // stdout is gone but the process lives on: it can no longer report, so stop it.
                // This is a failure, not a requested stop.
                LOG.warn("[{}] helper closed its output but kept running; stopping it", name);
                stopProcess();
            }
            code = process.waitFor();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            code = -1;
        }
        LIVE.remove(this);
        if (closing) {
            LOG.info("[{}] helper stopped (exit {})", name, Integer.valueOf(code));
        } else {
            LOG.error("[{}] helper exited unexpectedly (exit {})", name, Integer.valueOf(code));
        }
        try {
            listener.onExit(code, closing);
        } catch (RuntimeException e) {
            LOG.error("[{}] exit handler failed: {}", name, LogSafe.text(e));
        }
    }

    private void deliver(Listener listener, HelperEvent event) {
        try {
            listener.onEvent(event);
        } catch (RuntimeException e) {
            LOG.error("[{}] event handler failed: {}", name, LogSafe.text(e));
        }
    }

    /** Logs why a line was rejected and its length, never its text (it could hold a join code). */
    private int complain(int bad, String why, int length) {
        if (bad < LOGGED_BAD_LINES) {
            LOG.warn("[{}] ignored helper output ({}, {} chars)", name, LogSafe.text(why), length);
        } else if (bad == LOGGED_BAD_LINES) {
            LOG.warn("[{}] ignoring further bad helper output", name);
        }
        return bad + 1;
    }

    private void readLogs() {
        BoundedLines lines = new BoundedLines(new BufferedInputStream(process.getErrorStream()), MAX_LOG_LINE);
        try {
            BoundedLines.Line line;
            while ((line = lines.next()) != null) {
                LOG.info("[{}] {}{}", name, LogSafe.text(line.text()), line.truncated() ? " …" : "");
            }
        } catch (IOException ignored) {
            // process ended
        }
    }

    /** Stop the helper and wait until it has really exited. Safe to call more than once. */
    @Override
    public void close() {
        closing = true;
        stopProcess();
    }

    /** Stop the process and wait for it, without marking the stop as requested. */
    private void stopProcess() {
        if (!process.isAlive()) {
            return;
        }
        try {
            try {
                process.getOutputStream().close();
            } catch (IOException ignored) {
                // already closed
            }
            if (process.waitFor(STDIN_GRACE_MS, TimeUnit.MILLISECONDS)) {
                return;
            }
            LOG.warn("[{}] helper did not stop after stdin closed; sending SIGTERM", name);
            process.destroy();
            if (process.waitFor(TERM_GRACE_MS, TimeUnit.MILLISECONDS)) {
                return;
            }
            LOG.warn("[{}] helper ignored SIGTERM; killing it", name);
            process.destroyForcibly();
            if (!process.waitFor(KILL_WAIT_MS, TimeUnit.MILLISECONDS)) {
                LOG.error("[{}] helper (pid {}) is still running after a kill", name, process.pid());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
        }
    }

    /** Close every live helper, in parallel. Used by the JVM shutdown hook. */
    public static void closeAll() {
        List<Thread> threads = new ArrayList<>();
        for (Helper h : List.copyOf(LIVE)) {
            Thread t = new Thread(h::close, "p2pjoin-stop-" + h.name);
            t.start();
            threads.add(t);
        }
        for (Thread t : threads) {
            try {
                t.join(STDIN_GRACE_MS + TERM_GRACE_MS + KILL_WAIT_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    static int liveCount() {
        return LIVE.size();
    }
}
