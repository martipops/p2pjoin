package net.martipops.p2pjoin.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The host's view of who came in by code: each admitted peer (the helper's peer id) with its path
 * (direct or relayed) and round trip, and each Minecraft player who came through one.
 *
 * <p>Players are matched to peers by the exact local endpoint: the helper reports each forwarded stream's
 * local address and port ({@code forward}) when it connects to Minecraft, and Minecraft sees the player
 * arrive from that same endpoint. Only streams that are still open count ({@code forward_closed} ends one),
 * so an old port can't label an unrelated player. One peer may carry several players (one per stream).
 *
 * <p>Each change to who is playing is reported once, whichever event comes first: the stream closing, the
 * peer disconnecting, or Minecraft removing the player.
 */
public final class HostPeers {
    /** A peer as shown, for one player: {@code path} is direct, relay or unknown; {@code rttMs} may be null. */
    public record Peer(String id, String path, Long rttMs, String player) {
        /** "direct · 18 ms", "relayed (slower) · 95 ms", "finding a path". */
        public String pathText() {
            String p = switch (path) {
                case "direct" -> "direct";
                case "relay" -> "relayed (slower)";
                default -> "finding a path";
            };
            return rttMs == null || "unknown".equals(path) ? p : p + " · " + rttMs + " ms";
        }
    }

    private record Link(String path, Long rttMs) {}

    private record Player(String peer, String endpoint) {}

    private final Map<String, Link> peers = new HashMap<>();
    /** Open forwarded streams: "ip:port" → peer. */
    private final Map<String, String> live = new HashMap<>();
    /** Playing by code, in arrival order: name → where they came from. */
    private final Map<String, Player> players = new LinkedHashMap<>();

    /** The endpoint key for an address and port, the same for the helper's text and Java's InetAddress. */
    public static String endpoint(String ip, int port) {
        String a = ip;
        try {
            // A literal (never a name, so no lookup): normalizes "::1" and "0:0:0:0:0:0:0:1", and IPv4-mapped forms.
            if (ip.matches("[0-9a-fA-F:.]+")) {
                a = java.net.InetAddress.getByName(ip).getHostAddress();
            }
        } catch (java.net.UnknownHostException e) {
            // keep the text as it is
        }
        return a.toLowerCase(java.util.Locale.ROOT) + "|" + port;
    }

    public synchronized void connected(String peer) {
        peers.putIfAbsent(peer, new Link("unknown", null));
    }

    /** True if this peer carries a player and its path changed kind (direct or relayed): worth telling. */
    public synchronized boolean path(String peer, String path, Long rttMs) {
        Link old = peers.get(peer);
        if (old == null) {
            return false;
        }
        peers.put(peer, new Link(path, rttMs));
        return !old.path().equals(path) && players.values().stream().anyMatch(p -> p.peer().equals(peer));
    }

    public synchronized void forward(String peer, String endpoint) {
        if (peers.containsKey(peer)) {
            live.put(endpoint, peer);
        }
    }

    /** {@code peer}'s forwarded stream from {@code port} ended. True if that removed a player. */
    public synchronized boolean forwardClosed(String peer, int port) {
        String suffix = "|" + port;
        List<String> gone = new ArrayList<>();
        live.forEach((e, p) -> {
            if (p.equals(peer) && e.endsWith(suffix)) {
                gone.add(e);
            }
        });
        gone.forEach(live::remove);
        return players.values().removeIf(p -> gone.contains(p.endpoint()));
    }

    /** A peer's connection is gone, with all its streams. True if that removed a player. */
    public synchronized boolean disconnected(String peer) {
        peers.remove(peer);
        live.values().removeIf(peer::equals);
        return players.values().removeIf(p -> p.peer().equals(peer));
    }

    /** A player logged in from {@code endpoint}. True if that is an open stream that came in by code. */
    public synchronized boolean playerJoined(String endpoint, String player) {
        String peer = live.get(endpoint);
        if (peer == null) {
            return false;
        }
        players.put(player, new Player(peer, endpoint));
        return true;
    }

    /** A player left the game. True if they had come in by code and were still counted. */
    public synchronized boolean playerLeft(String player) {
        return players.remove(player) != null;
    }

    public synchronized void clear() {
        peers.clear();
        live.clear();
        players.clear();
    }

    /** Players who came in by code, in arrival order, each with their peer's path. */
    public synchronized List<Peer> players() {
        List<Peer> out = new ArrayList<>();
        players.forEach((name, p) -> {
            Link l = peers.getOrDefault(p.peer(), new Link("unknown", null));
            out.add(new Peer(p.peer(), l.path(), l.rttMs(), name));
        });
        return out;
    }

    /** "no friends yet", "1 friend playing", "2 friends playing". */
    public static String summary(List<Peer> players) {
        int n = players.size();
        return n == 0 ? "no friends yet" : n == 1 ? "1 friend playing" : n + " friends playing";
    }

    /** The console's one line: "P2P: ready · 2 players by code (1 direct, 1 relayed)". */
    public static String consoleLine(String state, List<Peer> players) {
        int direct = 0;
        int relay = 0;
        for (Peer p : players) {
            if ("direct".equals(p.path())) {
                direct++;
            } else if ("relay".equals(p.path())) {
                relay++;
            }
        }
        int n = players.size();
        String line = "P2P: " + state + " · " + n + (n == 1 ? " player" : " players") + " by code";
        if (n > 0) {
            line += " (" + direct + " direct, " + relay + " relayed"
                    + (n > direct + relay ? ", " + (n - direct - relay) + " finding a path" : "") + ")";
        }
        return line;
    }

    /** /p2pjoin status: the console line, then who: "Alex (direct), Sam (relayed)". */
    public static String statusText(String state, List<Peer> players) {
        String line = consoleLine(state, players);
        if (players.isEmpty()) {
            return line;
        }
        List<String> who = new ArrayList<>();
        for (Peer p : players) {
            who.add(p.player() + " (" + ("relay".equals(p.path()) ? "relayed" : "direct".equals(p.path()) ? "direct" : "finding a path") + ")");
        }
        return line + ": " + String.join(", ", who);
    }
}
