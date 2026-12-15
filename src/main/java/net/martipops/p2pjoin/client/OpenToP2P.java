package net.martipops.p2pjoin.client;

import java.net.InetAddress;
import net.martipops.p2pjoin.P2PJoin;
import net.martipops.p2pjoin.core.PauseAnchor;
import net.martipops.p2pjoin.core.SideButton;
import net.martipops.p2pjoin.server.HostTunnel;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.network.chat.Component;
import net.minecraft.client.gui.screens.Screen;

/**
 * The "Open to P2P" button beside Open to LAN on the pause screen of a singleplayer world.
 *
 * <p>If the world isn't published yet, it is published on loopback only, without the LAN
 * announcement (see the publish mixin), with commands off for guests: the join code is then the
 * only way in. A world already opened to LAN stays reachable on the LAN as the host chose. Then
 * {@link HostTunnel#openWorld} starts the helper; the code arrives in the host's chat.
 */
public final class OpenToP2P {
    private static final int WIDTH = 80;
    private static final int HEIGHT = 20;
    /** PauseScreen.BUTTON_WIDTH_FULL: two half buttons and the gap between them. */
    private static final int PAUSE_ROW_WIDTH = 204;
    /** The buttons we sit beside ({@link PauseAnchor}): Open to LAN up to 26.1.2, World Options from 26.3. */
    private static final java.util.List<Component> ANCHORS =
            PauseAnchor.KEYS.stream().map(k -> (Component) Component.translatable(k)).toList();

    /**
     * 127.0.0.1, not {@code getLoopbackAddress()}: with IPv6 preferred (as NeoForge sets) that is ::1,
     * and the helper dials 127.0.0.1.
     */
    public static final InetAddress LOOPBACK_V4 = loopbackV4();

    private static InetAddress loopbackV4() {
        try {
            return InetAddress.getByAddress("localhost", new byte[] {127, 0, 0, 1});
        } catch (java.net.UnknownHostException e) {
            throw new IllegalStateException(e); // only for a wrong-length address
        }
    }

    /** Read by the publish mixin: true only during our own publishServer call. */
    private static volatile boolean loopbackPublish;

    private OpenToP2P() {}

    public static boolean loopbackPublish() {
        return loopbackPublish;
    }

    /**
     * After a screen's init (the loader's screen event, with the screen's widgets): the button to add,
     * or null if this isn't a singleplayer world's pause menu.
     */
    public static Button pauseButton(Screen screen, Iterable<? extends GuiEventListener> listeners) {
        if (!(screen instanceof PauseScreen pause) || !pause.showsPauseMenu()) {
            return null;
        }
        Minecraft mc = Minecraft.getInstance();
        IntegratedServer server = mc.getSingleplayerServer();
        if (server == null) {
            return null;
        }
        AbstractWidget anchor = null;
        for (GuiEventListener l : listeners) {
            if (l instanceof AbstractWidget w && ANCHORS.contains(w.getMessage())) {
                anchor = w;
            }
        }
        if (anchor == null) {
            return null;
        }
        // The anchor is the right half of its row, which is the pause menu's full width.
        int rowRight = anchor.getX() + anchor.getWidth();
        SideButton.Pos pos = SideButton.place(screen.width, rowRight - PAUSE_ROW_WIDTH, rowRight,
                anchor.getY(), WIDTH);
        int x = pos.x();
        int y = pos.y();

        boolean open = HostTunnel.isOpenWorld(server);
        HostTunnel.State state = HostTunnel.state();
        Button button;
        if (open && state == HostTunnel.State.READY) {
            button = Button.builder(Component.literal("Copy P2P code"), b -> copyCode(mc))
                    .bounds(x, y, WIDTH, HEIGHT)
                    .tooltip(Tooltip.create(Component.literal(
                            "Copies this world's join code. /p2pjoin stop closes the world to P2P.")))
                    .build();
        } else if (open) {
            button = Button.builder(Component.literal("P2P opening…"), b -> { }).bounds(x, y, WIDTH, HEIGHT).build();
            button.active = false;
        } else {
            String tip = "Friends join with a code, from anywhere: no port forwarding. Only people you give the code "
                    + "to can join; it changes each time.";
            if (state == HostTunnel.State.FAILED && !HostTunnel.detail().isBlank()) {
                tip += "\nLast try failed: " + HostTunnel.detail();
            }
            button = Button.builder(Component.literal("Open to P2P"), b -> open(mc, server))
                    .bounds(x, y, WIDTH, HEIGHT)
                    .tooltip(Tooltip.create(Component.literal(tip)))
                    .build();
        }
        return button;
    }

    private static void open(Minecraft mc, IntegratedServer server) {
        if (HostTunnel.isOpenWorld(server)) {
            mc.setScreen(null);
            return; // a second click (or a second button from a rebuilt screen) while it opens
        }
        if (!server.isPublished()) {
            int port = freeLoopbackPort();
            boolean ok;
            loopbackPublish = true;
            try {
                //? if >=26.3 {
                /*ok = server.publishServer(net.minecraft.server.MinecraftServer.MultiplayerScope.LAN, false, port);
                *///?} else {
                ok = server.publishServer(null, false, port);
                //?}
            } finally {
                loopbackPublish = false;
            }
            if (!ok) {
                mc.setScreen(null);
                mc.gui.getChat().addClientSystemMessage(Component.literal("P2P: could not open the world on a local port."));
                return;
            }
            P2PJoin.LOG.info("P2P: world published on 127.0.0.1:{} (loopback only, no LAN announcement)", port);
        }
        HostTunnel.openWorld(server);
        mc.setScreen(null);
        mc.gui.getChat().addClientSystemMessage(Component.literal("P2P: opening… the join code will appear here."));
        mc.updateTitle();
    }

    /**
     * A free TCP port, probed on 127.0.0.1 (vanilla's HttpUtil.getAvailablePort probes every
     * address). As with vanilla, another program could take it before the world binds it; then
     * publishing fails and the host is told.
     */
    private static int freeLoopbackPort() {
        try (java.net.ServerSocket probe = new java.net.ServerSocket(0, 1, LOOPBACK_V4)) {
            return probe.getLocalPort();
        } catch (java.io.IOException e) {
            return FALLBACK_PORT;
        }
    }

    /** What vanilla falls back to when it can't probe a port. */
    private static final int FALLBACK_PORT = 25564;

    private static void copyCode(Minecraft mc) {
        String code = HostTunnel.code();
        mc.setScreen(null);
        if (code == null) {
            mc.gui.getChat().addClientSystemMessage(Component.literal("P2P: no code right now."));
            return;
        }
        mc.keyboardHandler.setClipboard(code);
        mc.gui.getChat().addClientSystemMessage(Component.literal("P2P: join code copied."));
    }
}
