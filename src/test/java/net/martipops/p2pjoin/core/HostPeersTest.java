package net.martipops.p2pjoin.core;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

/** The host sees who came in by code, matched by the live stream's exact endpoint, and counts each change once. */
class HostPeersTest {
    static String ep(int port) {
        return HostPeers.endpoint("127.0.0.1", port);
    }

    @Test
    void peersBecomePlayersByEndpoint() {
        HostPeers h = new HostPeers();
        h.connected("aa");
        h.connected("bb");
        h.path("aa", "direct", 18L);
        h.path("bb", "relay", 95L);
        h.forward("aa", ep(50001));
        h.forward("bb", ep(50002));
        assertEquals("no friends yet", HostPeers.summary(h.players()));
        assertTrue(h.playerJoined(ep(50001), "Alex"));
        assertTrue(h.playerJoined(ep(50002), "Sam"));
        assertFalse(h.playerJoined(ep(50003), "LanPlayer"), "not by code");
        assertFalse(h.playerJoined(HostPeers.endpoint("192.168.1.5", 50001), "SamePortOtherHost"));
        List<HostPeers.Peer> ps = h.players();
        assertEquals(List.of("Alex", "Sam"), ps.stream().map(HostPeers.Peer::player).toList());
        assertEquals("direct · 18 ms", ps.get(0).pathText());
        assertEquals("relayed (slower) · 95 ms", ps.get(1).pathText());
        assertEquals("P2P: ready · 2 players by code (1 direct, 1 relayed)", HostPeers.consoleLine("ready", ps));
        assertEquals("P2P: ready · 2 players by code (1 direct, 1 relayed): Alex (direct), Sam (relayed)",
                HostPeers.statusText("ready", ps));
        assertTrue(h.path("bb", "direct", 20L), "a player's path changed kind");
        assertFalse(h.path("bb", "direct", 25L), "only the round trip changed");
    }

    @Test
    void aClosedStreamsPortCantLabelSomeoneElse() {
        HostPeers h = new HostPeers();
        h.connected("aa");
        h.forward("aa", ep(50001)); // a server-list ping: opened and closed, no player
        assertFalse(h.forwardClosed("aa", 50001));
        assertFalse(h.playerJoined(ep(50001), "LocalPlayer"), "the OS may reuse the port for a local player");
    }

    @Test
    void onePeerCanCarryTwoPlayers() {
        HostPeers h = new HostPeers();
        h.connected("aa");
        h.forward("aa", ep(50001));
        h.forward("aa", ep(50002));
        assertTrue(h.playerJoined(ep(50001), "Alex"));
        assertTrue(h.playerJoined(ep(50002), "Alt"));
        assertEquals(List.of("Alex", "Alt"), h.players().stream().map(HostPeers.Peer::player).toList());
        assertTrue(h.forwardClosed("aa", 50002));
        assertEquals(List.of("Alex"), h.players().stream().map(HostPeers.Peer::player).toList());
    }

    @Test
    void eachDepartureIsCountedOnceWhateverComesFirst() {
        HostPeers h = new HostPeers();
        h.connected("aa");
        h.forward("aa", ep(50001));
        h.playerJoined(ep(50001), "Alex");
        assertTrue(h.disconnected("aa"), "peer gone first: Alex leaves now");
        assertFalse(h.playerLeft("Alex"), "Minecraft's removal later is not a second change");

        h.connected("bb");
        h.forward("bb", ep(50002));
        h.playerJoined(ep(50002), "Sam");
        assertTrue(h.playerLeft("Sam"), "Minecraft first");
        assertFalse(h.forwardClosed("bb", 50002));
        assertFalse(h.disconnected("bb"));
    }

    @Test
    void endpointsCompareAsAddresses() {
        assertEquals(HostPeers.endpoint("::1", 5), HostPeers.endpoint("0:0:0:0:0:0:0:1", 5));
        assertEquals(HostPeers.endpoint("10.0.0.2", 5), HostPeers.endpoint("::ffff:10.0.0.2", 5));
        assertNotEquals(HostPeers.endpoint("10.0.0.2", 5), HostPeers.endpoint("10.0.0.2", 6));
    }

    @Test
    void unknownPeersAndPathsAreIgnoredOrNamedPlainly() {
        HostPeers h = new HostPeers();
        h.forward("zz", ep(1));
        assertFalse(h.path("zz", "relay", 1L));
        assertFalse(h.playerJoined(ep(1), "X"));
        h.connected("aa");
        h.forward("aa", ep(2));
        h.playerJoined(ep(2), "Y");
        assertEquals("finding a path", h.players().get(0).pathText());
        assertEquals("P2P: ready · 1 player by code (0 direct, 0 relayed, 1 finding a path)",
                HostPeers.consoleLine("ready", h.players()));
        h.clear();
        assertTrue(h.players().isEmpty());
    }
}
