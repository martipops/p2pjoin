package net.martipops.p2pjoin.core;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** P2 lifecycle: exits are reported once, after the last event; close() confirms the process is gone. */
class HelperProcessTest {
    @TempDir Path tmp;

    record Exit(int code, boolean requested) {}

    static final class Recorder implements Helper.Listener {
        final List<Object> seen = new CopyOnWriteArrayList<>();
        final CountDownLatch exited = new CountDownLatch(1);
        final CountDownLatch listening = new CountDownLatch(1);

        @Override
        public void onEvent(HelperEvent e) {
            seen.add(e);
            if (e instanceof HelperEvent.Listening) {
                listening.countDown();
            }
        }

        @Override
        public void onExit(int code, boolean requested) {
            seen.add(new Exit(code, requested));
            exited.countDown();
        }

        long exits() {
            return seen.stream().filter(x -> x instanceof Exit).count();
        }
    }

    NativeStore storeFor(byte[] binary) throws IOException {
        Path base = tmp.resolve("cache");
        Files.createDirectory(base, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        String plat = NativeStore.platform();
        byte[] manifest = ("{\"platforms\":{\"" + plat + "\":{\"file\":\"p2pjoin-helper\",\"sha256\":\"" + NativeStore.sha256(binary)
                + "\",\"size\":" + binary.length + "}}}").getBytes(StandardCharsets.UTF_8);
        return new NativeStore(base.resolve("helpers"), n -> n.equals("natives/manifest.json") ? new ByteArrayInputStream(manifest)
                : n.equals("natives/" + plat + "/p2pjoin-helper") ? new ByteArrayInputStream(binary) : null, plat);
    }

    NativeStore realHelper() throws IOException {
        return storeFor(Files.readAllBytes(Path.of(System.getProperty("p2pjoin.test.helper"))));
    }

    static String validCode() {
        return "a".repeat(52).replaceFirst("a{4}$", "aaaq") + "." + "a".repeat(24);
    }

    @Test
    void requestedStopIsConfirmedAndReportedOnce() throws Exception {
        int udp;
        try (DatagramSocket s = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
            udp = s.getLocalPort();
        }
        Recorder r = new Recorder();
        // A real connect helper (offline, pointed at nothing): it listens and waits.
        String code = "dmvbt6tqmvkyy7ypvzl5qbgk5zvmzcd7vd3zrgeo5fbuuxjmjfza." + "a".repeat(24);
        Helper h = Helper.start(realHelper(), "t1", List.of("connect", code, "--offline-test", "--direct-addr", "127.0.0.1:" + udp), r);
        assertTrue(r.listening.await(15, TimeUnit.SECONDS), "listening: " + r.seen);
        int port = r.seen.stream().filter(x -> x instanceof HelperEvent.Listening).map(x -> ((HelperEvent.Listening) x).port()).findFirst().orElseThrow();
        h.close();
        assertFalse(h.isAlive(), "close() returns only after the exit");
        assertTrue(r.exited.await(5, TimeUnit.SECONDS));
        assertEquals(1, r.exits());
        assertEquals(new Exit(0, true), r.seen.getLast(), "exit comes after every event: " + r.seen);
        try (ServerSocket s = new ServerSocket(port, 1, InetAddress.getByAddress(new byte[] {127, 0, 0, 1}))) {
            assertEquals(port, s.getLocalPort(), "loopback port released");
        }
    }

    @Test
    void unexpectedExitIsReportedWithTheFatalError() throws Exception {
        Recorder r = new Recorder();
        Helper.start(realHelper(), "t2", List.of("connect", "not-a-code"), r);
        assertTrue(r.exited.await(15, TimeUnit.SECONDS));
        assertEquals(new Exit(1, false), r.seen.getLast());
        assertTrue(r.seen.stream().anyMatch(x -> x instanceof HelperEvent.Error e && e.fatal()), r.seen.toString());
    }

    @Test
    void aHelperThatIgnoresStdinAndSigtermIsKilledAndConfirmed() throws Exception {
        byte[] stubborn = "#!/bin/sh\ntrap '' TERM\nwhile :; do sleep 0.2; done\n".getBytes(StandardCharsets.UTF_8);
        Recorder r = new Recorder();
        Helper h = Helper.start(storeFor(stubborn), "t3", List.of(), r);
        long t = System.nanoTime();
        h.close();
        assertFalse(h.isAlive());
        assertTrue(System.nanoTime() - t < TimeUnit.SECONDS.toNanos(12));
        assertTrue(r.exited.await(5, TimeUnit.SECONDS));
        assertTrue(((Exit) r.seen.getLast()).requested());
    }

    @Test
    void badOutputBeforeReadyIsFatalAndStopsTheHelper() throws Exception {
        String script = "#!/bin/sh\n"
                + "head -c 100000 /dev/zero | tr '\\\\0' x; echo\n"
                + "sleep 30\n";
        Recorder r = new Recorder();
        long t = System.nanoTime();
        Helper.start(storeFor(script.getBytes(StandardCharsets.UTF_8)), "t4", List.of(), r);
        assertTrue(r.exited.await(15, TimeUnit.SECONDS), "stopped, not left running: " + r.seen);
        assertTrue(System.nanoTime() - t < TimeUnit.SECONDS.toNanos(14));
        assertEquals(2, r.seen.size(), r.seen.toString());
        assertTrue(r.seen.get(0) instanceof HelperEvent.Error e && e.fatal(), r.seen.toString());
        assertFalse(((Exit) r.seen.get(1)).requested(), "a broken helper is a failure, not a requested stop");
    }

    @Test
    void badOutputAfterReadyIsSkipped() throws Exception {
        String script = "#!/bin/sh\n"
                + "echo '{\"event\":\"listening\",\"port\":5555}'\n"
                + "echo 'garbage'\n"
                + "echo '{\"event\":\"listening\",\"port\":0}'\n"
                + "echo '{\"event\":\"listening\",\"port\":6666}'\n";
        Recorder r = new Recorder();
        Helper.start(storeFor(script.getBytes(StandardCharsets.UTF_8)), "t5", List.of(), r);
        assertTrue(r.exited.await(10, TimeUnit.SECONDS));
        assertEquals(List.of(new HelperEvent.Listening(5555), new HelperEvent.Listening(6666), new Exit(0, false)), r.seen);
    }

    @Test
    void losingStdoutWhileAliveIsAnUnrequestedExit() throws Exception {
        // Closes its stdout and keeps running: the mod can't hear it any more, so it stops it and
        // reports a failure (not an operator stop).
        String script = "#!/bin/sh\n"
                + "echo '{\"event\":\"listening\",\"port\":5555}'\n"
                + "exec 1>&-\n"
                + "sleep 60\n";
        Recorder r = new Recorder();
        Helper h = Helper.start(storeFor(script.getBytes(StandardCharsets.UTF_8)), "t6", List.of(), r);
        assertTrue(r.exited.await(20, TimeUnit.SECONDS), r.seen.toString());
        assertFalse(h.isAlive());
        assertEquals(new Exit(((Exit) r.seen.getLast()).code(), false), r.seen.getLast());
    }

    @Test
    void theJoinCodeGoesOverStdinNotTheProcessArguments() throws Exception {
        int udp;
        try (DatagramSocket s = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
            udp = s.getLocalPort();
        }
        Recorder r = new Recorder();
        String token = "b".repeat(24);
        String code = "dmvbt6tqmvkyy7ypvzl5qbgk5zvmzcd7vd3zrgeo5fbuuxjmjfza." + token;
        try (Helper h = Helper.start(realHelper(), "t7", List.of("connect", "-", "--offline-test", "--direct-addr", "127.0.0.1:" + udp), code, r)) {
            assertTrue(r.listening.await(15, TimeUnit.SECONDS), "the helper read the code from stdin: " + r.seen);
            String cmdline = Files.readString(Path.of("/proc/" + h.pid() + "/cmdline"));
            assertFalse(cmdline.contains(token), "token in the process arguments: " + cmdline);
        }
    }

    @Test
    void aRelativeDevOverrideStillRuns() throws Exception {
        // The child runs in the executable's folder; a relative -Dp2pjoin.helper must be made
        // absolute first or the start fails with "no such file".
        Path dir = Files.createDirectories(tmp.resolve("devhelper"));
        Path script = dir.resolve("fake-helper");
        Files.writeString(script, "#!/bin/sh\necho '{\"event\":\"listening\",\"port\":7777}'\n");
        Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwx------"));
        String relative = Path.of("").toAbsolutePath().relativize(script).toString();
        assertFalse(Path.of(relative).isAbsolute());
        String before = System.getProperty(Helper.DEV_OVERRIDE_PROPERTY);
        System.setProperty(Helper.DEV_OVERRIDE_PROPERTY, relative);
        try {
            Recorder r = new Recorder();
            Helper.start(storeFor(new byte[] {1}), "t8", List.of(), r);
            assertTrue(r.exited.await(10, TimeUnit.SECONDS));
            assertEquals(new HelperEvent.Listening(7777), r.seen.get(0), r.seen.toString());
        } finally {
            if (before == null) {
                System.clearProperty(Helper.DEV_OVERRIDE_PROPERTY);
            } else {
                System.setProperty(Helper.DEV_OVERRIDE_PROPERTY, before);
            }
        }
    }
}
