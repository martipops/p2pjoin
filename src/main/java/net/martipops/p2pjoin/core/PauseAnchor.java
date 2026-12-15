package net.martipops.p2pjoin.core;

import java.util.List;

/**
 * Which vanilla pause-menu button the "Open to P2P" button sits beside: the right half of a full-width
 * row (two half buttons and their gap). Up to 26.1.2 that is Open to LAN (or Player Reporting, which
 * takes its place when LAN is greyed out); from 26.3 Open to LAN is gone into World Options, which is the
 * right half of the Options row. VanillaLogSitesTest checks each key against the node's PauseScreen.
 */
public final class PauseAnchor {
    //? if >=26.3 {
    /*public static final List<String> KEYS = List.of("options.worldOptions.button");
    *///?} else {
    public static final List<String> KEYS = List.of("menu.shareToLan", "menu.playerReporting");
    //?}

    private PauseAnchor() {}
}
