package net.martipops.p2pjoin.core;

import java.util.ArrayList;
import java.util.List;

/**
 * The text of {@code /p2pjoin} and {@code /p2pjoin help}: every subcommand, one line each, what it does
 * and who may run it. Kept free of Minecraft classes so it is tested on its own; HostTunnel registers
 * the subcommands under these same names.
 */
public final class CommandHelp {
    public static final String ROOT = "p2pjoin";
    public static final String HELP = "help";
    public static final String STATUS = "status";
    public static final String CODE = "code";
    public static final String ROTATE = "rotate";
    public static final String STOP = "stop";

    /** Who may run a subcommand, matching the permission level HostTunnel requires for it. */
    public enum Who {
        ANYONE("anyone"),
        OP2("server: ops level 2+ and the console; singleplayer: the world's host"),
        OP3("server: ops level 3+ and the console; singleplayer: the world's host"),
        OP4("server: ops level 4 and the console; singleplayer: the world's host"),
        WORLD_HOST("singleplayer: the world's host; a server's tunnel stops with the server");

        final String text;

        Who(String text) {
            this.text = text;
        }
    }

    public record Entry(String name, String what, Who who) {}

    public static final List<Entry> ENTRIES = List.of(
            new Entry(HELP, "this list (same as a bare /" + ROOT + ")", Who.ANYONE),
            new Entry(STATUS, "is the P2P tunnel READY, starting or FAILED, and why", Who.OP2),
            new Entry(CODE, "the join code: click-to-copy in game, printed over RCON, the file path on the console",
                    Who.OP3),
            new Entry(ROTATE, "make a new code; the old one stops working and players who came in with it are disconnected", Who.OP4),
            new Entry(STOP, "close the world to P2P; players who came in by code are disconnected", Who.WORLD_HOST));

    private CommandHelp() {}

    /** The usage lines, header first. */
    public static List<String> lines() {
        List<String> out = new ArrayList<>();
        out.add("P2P Join commands:");
        for (Entry e : ENTRIES) {
            out.add("  /" + ROOT + " " + e.name() + " - " + e.what() + " [" + e.who().text + "]");
        }
        return out;
    }

    public static String text() {
        return String.join("\n", lines());
    }
}
