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
        OP2("op 2+ or world host"),
        OP3("op 3+ or world host"),
        OP4("op 4 or world host"),
        WORLD_HOST("world host");

        final String text;

        Who(String text) {
            this.text = text;
        }
    }

    public record Entry(String name, String what, Who who) {}

    /** Short on purpose: it's read in chat. The README has the long version. */
    public static final List<Entry> ENTRIES = List.of(
            new Entry(HELP, "this list", Who.ANYONE),
            new Entry(STATUS, "is P2P up, who joined by code", Who.OP2),
            new Entry(CODE, "the join code (click to copy)", Who.OP3),
            new Entry(ROTATE, "new code, old one stops working", Who.OP4),
            new Entry(STOP, "close your world to P2P", Who.WORLD_HOST));

    private CommandHelp() {}

    /** The usage lines, header first. */
    public static List<String> lines() {
        List<String> out = new ArrayList<>();
        out.add("P2P Join (friends use Multiplayer > Join by code):");
        for (Entry e : ENTRIES) {
            out.add("  /" + ROOT + " " + e.name() + " - " + e.what() + " [" + e.who().text + "]");
        }
        return out;
    }

    public static String text() {
        return String.join("\n", lines());
    }
}
