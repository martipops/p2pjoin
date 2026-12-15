package net.martipops.p2pjoin.core;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class PolicyAndAddressTest {
    static final String CODE = "a".repeat(52) + "." + "b".repeat(24);

    // ---- P2: client address checks ---------------------------------------------------------

    @Test
    void deniedCodeNeverStartsAHelper() {
        AtomicInteger starts = new AtomicInteger();
        var r = CodeResolver.resolve(CODE, h -> false, c -> {
            starts.incrementAndGet();
            return new InetSocketAddress("127.0.0.1", 1);
        }, a -> true);
        assertInstanceOf(CodeResolver.Result.Denied.class, r);
        assertEquals(0, starts.get());
    }

    @Test
    void resolvedAddressIsCheckedToo() {
        var r = CodeResolver.resolve(CODE + ".p2p", h -> true, c -> new InetSocketAddress("127.0.0.1", 5), a -> false);
        assertInstanceOf(CodeResolver.Result.Denied.class, r);
    }

    @Test
    void allowedCodeResolvesAndOtherHostsPassThrough() {
        var ok = CodeResolver.resolve(CODE.toUpperCase(), h -> true, c -> new InetSocketAddress("127.0.0.1", 5), a -> true);
        assertEquals(5, ((CodeResolver.Result.Resolved) ok).address().getPort());
        assertInstanceOf(CodeResolver.Result.NotACode.class, CodeResolver.resolve("mc.example.net", h -> false, c -> null, a -> false));
        assertInstanceOf(CodeResolver.Result.NotACode.class, CodeResolver.resolve("a".repeat(52), h -> true, c -> null, a -> true),
                "an id without a token is not a code");
    }

    @Test
    void helperFailureIsADenial() {
        var r = CodeResolver.resolve(CODE, h -> true, c -> { throw new IOException("too many"); }, a -> true);
        assertEquals("too many", ((CodeResolver.Result.Denied) r).why());
    }

    // ---- P3: bind address ------------------------------------------------------------------

    static final TargetAddress.Resolver NO_DNS = h -> InetAddress.getByName(h);

    @Test
    void targetFromBindSettings() throws IOException {
        assertEquals("127.0.0.1:25565", TargetAddress.derive("", 25565, NO_DNS));
        assertEquals("127.0.0.1:25565", TargetAddress.derive(null, 25565, NO_DNS));
        assertEquals("127.0.0.1:25565", TargetAddress.derive("0.0.0.0", 25565, NO_DNS));
        assertEquals("[0:0:0:0:0:0:0:1]:25565", TargetAddress.derive("::", 25565, NO_DNS));
        assertEquals("192.168.1.5:25570", TargetAddress.derive(" 192.168.1.5 ", 25570, NO_DNS));
        assertEquals("[2001:db8:0:0:0:0:0:5]:25565", TargetAddress.derive("2001:db8::5", 25565, NO_DNS));
    }

    @Test
    void hostnamesAreResolvedToNumbers() throws IOException {
        TargetAddress.Resolver fake = h -> {
            if (h.equals("mc.lan")) {
                return InetAddress.getByAddress(h, new byte[] {10, 0, 0, 7});
            }
            throw new UnknownHostException(h);
        };
        assertEquals("10.0.0.7:25565", TargetAddress.derive("mc.lan", 25565, fake));
        IOException e = assertThrows(IOException.class, () -> TargetAddress.derive("nowhere.lan", 25565, fake));
        assertTrue(e.getMessage().contains("does not resolve"));
        assertThrows(IOException.class, () -> TargetAddress.derive("", 0, fake));
    }

    // ---- P2: login settings ----------------------------------------------------------------

    @Test
    void openServerBlocksTheTunnelUnlessAllowed() {
        assertFalse(HostPolicy.check(true, true, true, false, false).blocked());
        assertTrue(HostPolicy.check(false, true, true, false, false).blocked(), "offline mode");
        assertTrue(HostPolicy.check(true, false, true, false, false).blocked(), "no whitelist");
        assertTrue(HostPolicy.check(true, true, false, false, false).blocked(), "whitelist not enforced");
        var allowed = HostPolicy.check(false, false, false, false, true);
        assertFalse(allowed.blocked());
        assertTrue(allowed.warnings().size() >= 2, "still warned about");
    }

    @Test
    void preventProxyAndLoopbackSourceAreWarned() {
        var v = HostPolicy.check(true, true, true, true, false);
        assertFalse(v.blocked());
        assertTrue(v.warnings().stream().anyMatch(w -> w.contains("prevent-proxy-connections")));
        assertTrue(v.warnings().stream().anyMatch(w -> w.contains("IP bans")));
    }

    @Test
    void joinCodeParsing() {
        assertEquals(CODE, JoinCode.parse(" " + CODE.toUpperCase() + ".P2P "));
        assertNull(JoinCode.parse("a".repeat(52)));
        assertNull(JoinCode.parse(CODE + "x"));
        assertNull(JoinCode.parse(CODE.replace('a', '1')));
    }

    @Test
    void everyNameOfTheServerIsCheckedBeforeAHelperStarts() {
        String id = "dmvbt6tqmvkyy7ypvzl5qbgk5zvmzcd7vd3zrgeo5fbuuxjmjfza";
        String code = id + "." + "a".repeat(24);
        java.util.List<String> asked = new java.util.ArrayList<>();
        CodeResolver.resolve(code.toUpperCase() + ".P2P", n -> {
            asked.add(n);
            return true;
        }, c -> new java.net.InetSocketAddress("127.0.0.1", 1), a -> true);
        assertEquals(java.util.List.of(code.toUpperCase() + ".P2P", code, code + ".p2p", id + ".p2p", id), asked);
        // A block on the endpoint id holds whatever the token or spelling: nothing starts.
        for (String typed : java.util.List.of(code, code + ".p2p", " " + id.toUpperCase() + "." + "b".repeat(24) + " ")) {
            boolean[] started = {false};
            CodeResolver.Result r = CodeResolver.resolve(typed, n -> !n.equals(id + ".p2p"), c -> {
                started[0] = true;
                return new java.net.InetSocketAddress("127.0.0.1", 1);
            }, a -> true);
            assertTrue(r instanceof CodeResolver.Result.Denied, typed);
            assertFalse(started[0], "no helper for a blocked server: " + typed);
        }
    }

    @Test
    void linkLocalIpv6TargetsAreRefusedNotSilentlyUnscoped() throws Exception {
        java.net.InetAddress ll = java.net.InetAddress.getByName("fe80::1");
        java.io.IOException e = assertThrows(java.io.IOException.class, () -> TargetAddress.derive("fe80::1", 25565, h -> ll));
        assertTrue(e.getMessage().contains("link-local"), e.getMessage());
        java.net.InetAddress scoped = java.net.Inet6Address.getByAddress(null, ll.getAddress(), 2);
        assertThrows(java.io.IOException.class, () -> TargetAddress.derive("fe80::1%2", 25565, h -> scoped));
        assertEquals("[2001:db8:0:0:0:0:0:1]:25565", TargetAddress.derive("2001:db8::1", 25565, java.net.InetAddress::getByName));
    }

    @Test
    void aSingleplayerWorldNeedsOnlineModeButNoWhitelist() {
        assertFalse(HostPolicy.checkWorld(true, false).blocked());
        var offline = HostPolicy.checkWorld(false, false);
        assertTrue(offline.blocked());
        assertTrue(offline.blockers().get(0).contains("online-mode"));
        var allowed = HostPolicy.checkWorld(false, true);
        assertFalse(allowed.blocked(), "allowOpenServer turns it into a warning");
        assertTrue(allowed.warnings().stream().anyMatch(w -> w.contains("online-mode")));
    }
}
