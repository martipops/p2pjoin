package net.martipops.p2pjoin.core;

import java.util.Locale;

/**
 * What a player sees when joining by code doesn't work: what happened, in plain words, and what to do
 * about it. Built from the helper's own error text (connect.rs and TunnelPool), which stays in the log
 * for whoever debugs it.
 */
public final class JoinProblem {
    /** {@code what} happened; {@code todo} is the next step for the player. */
    public record Plain(String what, String todo) {}

    private JoinProblem() {}

    /** The box's contents can't be joined, before anything is started. */
    public static Plain of(JoinCode.Check check) {
        return switch (check) {
            case EMPTY -> new Plain("Paste the code your friend sent you.",
                    "The host gets it from their pause menu: Open to P2P.");
            case CUT_OFF -> new Plain("That code is cut off.",
                    "A code is " + JoinCode.LENGTH + " characters with a dot in it. Copy the whole thing again.");
            case NOT_A_CODE -> new Plain("That isn't a join code.",
                    "For a normal server address, use Direct Connection instead.");
            case OK -> new Plain("Looks like a join code.", "");
        };
    }

    /** Minecraft's own address checks refuse this server. */
    public static Plain blocked() {
        return new Plain("Minecraft's server blocklist doesn't allow this server.", "Ask your friend for another way to play, or check your server blocklist.");
    }

    /** The tunnel failed with the helper's message {@code message}. */
    public static Plain of(String message) {
        String m = message == null ? "" : message.toLowerCase(Locale.ROOT);
        if (m.contains("refused the join code")) {
            return new Plain("That code doesn't work any more.",
                    "Ask your friend for a new one: it changes each time they open their world.");
        }
        if (m.contains("too many p2p servers")) {
            return new Plain("Too many P2P worlds open at once.", "Wait a minute, then try again.");
        }
        if (m.contains("did not start") || m.contains("helper exited") || m.contains("binding the local port")) {
            return new Plain("P2P Join couldn't start its connection helper.",
                    "Try again. If it keeps happening, restart the game and look in logs/latest.log.");
        }
        if (m.contains("timed out") || m.contains("discovery") || m.contains("no addressing")
                || m.contains("unreachable") || m.contains("connection lost") || m.contains("closed")) {
            return new Plain("Couldn't reach your friend's world.",
                    "Check it's still open to P2P (their pause menu) and that you're both online, then try again.");
        }
        return new Plain("Couldn't connect.", "Try again, or ask your friend for a new code.");
    }
}
