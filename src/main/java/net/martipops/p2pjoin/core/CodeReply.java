package net.martipops.p2pjoin.core;

import java.nio.file.Path;

/**
 * How {@code /p2pjoin code} answers, by where it was asked. The code is a bearer secret, so it is
 * shown only where it doesn't land in a shared log:
 * <ul>
 *   <li><b>A player</b> (an admin in game): a "click to copy" message. The code is in the click
 *       action, not the text, so the client's chat log only records the label.</li>
 *   <li><b>RCON</b>: the code itself. The reply goes to the RCON client only; Minecraft doesn't log it.</li>
 *   <li><b>The server console</b>: console output is the server log, so it only says where the
 *       private code file is.</li>
 * </ul>
 */
public final class CodeReply {
    public enum Channel { PLAYER, RCON, CONSOLE }

    /** {@code text} is shown (and may be logged); {@code copyValue}, if set, is put behind a click-to-copy. */
    public record Reply(String text, String copyValue) {}

    private CodeReply() {}

    public static Reply forChannel(Channel ch, String code, Path codeFile) {
        return switch (ch) {
            case PLAYER -> new Reply("[Click to copy the P2P join code]", code);
            case RCON -> new Reply("P2P join code: " + code, null);
            case CONSOLE -> new Reply("P2P join code is in " + codeFile + " (readable by the server account only). "
                    + "It isn't printed here because the console is logged.", null);
        };
    }
}
