package net.martipops.p2pjoin.core;

import java.util.ArrayList;
import java.util.List;

/**
 * What the server's login settings mean for the tunnel.
 *
 * <p>A join code lets anyone who has it reach the Minecraft port, and every tunneled player
 * arrives from a loopback address. So account checks are what keep strangers out:
 * <ul>
 *   <li>Blockers (the tunnel won't start unless {@code host.allowOpenServer=true}): online-mode
 *       off, or the whitelist not on and enforced.</li>
 *   <li>Warnings: {@code prevent-proxy-connections=true} compares the session IP with the TCP
 *       source, which is now loopback, so it would reject legitimate tunneled players. IP bans
 *       and per-IP rules can't see players' real addresses either.</li>
 * </ul>
 */
public final class HostPolicy {
    public record Verdict(List<String> blockers, List<String> warnings) {
        public boolean blocked() {
            return !blockers.isEmpty();
        }
    }

    private HostPolicy() {}

    public static Verdict check(boolean onlineMode, boolean whitelist, boolean enforceWhitelist, boolean preventProxy,
            boolean allowOpenServer) {
        List<String> blockers = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        List<String> open = new ArrayList<>();
        if (!onlineMode) {
            open.add("online-mode is off (anyone can join under any name)");
        }
        if (!whitelist || !enforceWhitelist) {
            open.add("the whitelist is not on and enforced (white-list=true, enforce-whitelist=true)");
        }
        (allowOpenServer ? warnings : blockers).addAll(open);
        if (preventProxy) {
            warnings.add("prevent-proxy-connections=true will reject tunneled players: they arrive from 127.0.0.1, not the IP their session was made from");
        }
        warnings.add(LOOPBACK_WARNING);
        return new Verdict(blockers, warnings);
    }

    private static final String LOOPBACK_WARNING =
            "tunneled players all arrive from a loopback address: IP bans and per-IP limits don't apply to them; use name/UUID bans";

    /**
     * A singleplayer world opened to P2P. There is no whitelist: the code is the only gate, so it is
     * fresh each time the world is opened. Online-mode must still be on (it always is for a world
     * hosted from a logged-in game), so guests are who their account says they are.
     */
    public static Verdict checkWorld(boolean onlineMode, boolean allowOpenServer) {
        List<String> blockers = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        if (!onlineMode) {
            (allowOpenServer ? warnings : blockers).add("online-mode is off (anyone can join under any name)");
        }
        warnings.add(LOOPBACK_WARNING);
        return new Verdict(blockers, warnings);
    }
}
