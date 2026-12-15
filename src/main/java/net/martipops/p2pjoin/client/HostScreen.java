package net.martipops.p2pjoin.client;

import java.util.List;
import net.martipops.p2pjoin.core.HostPeers;
import net.martipops.p2pjoin.server.HostTunnel;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.MultiLineTextWidget;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

/**
 * The host's P2P screen, from the pause menu: is the world open, the join code with a Copy button (or
 * hidden, for streaming), what to send friends, and who came in by code and how. It follows the tunnel
 * live. Widgets only (no drawing of our own), so it is the same on every version.
 *
 * <p>The code is on this screen only: never in chat, a toast or the log.
 */
public final class HostScreen extends Screen {
    private static final int WIDTH = 300;
    private static final int ROW = 20;
    private static final int GAP = 4;
    private static final int LINE = 11;
    /** The code is 77 characters: three lines of this many fit the panel. */
    private static final int CODE_LINE = 26;
    private static final int MAX_FRIENDS_SHOWN = 6;

    private static final int GREEN = 0x55FF55;
    private static final int YELLOW = 0xFFFF55;
    private static final int ORANGE = 0xFFAA00;
    private static final int RED = 0xFF5555;
    private static final int GREY = 0xAAAAAA;

    private final Screen parent;
    /** What the widgets show; when it changes, they are rebuilt. */
    private String shown = "";
    /** The code these widgets show, and its revision: Copy copies exactly this, or nothing. */
    private String shownCode;
    private int shownRevision;

    public HostScreen(Screen parent) {
        super(Component.literal("P2P"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        shown = view();
        int w = Math.min(WIDTH, width - 2 * GAP);
        int x = (width - w) / 2;
        int y = Math.max(GAP, height / 2 - 120);
        HostTunnel.State state = HostTunnel.state();
        boolean open = server() != null && HostTunnel.isOpenWorld(server());
        int revision = HostTunnel.codeRevision();
        // Only a ready tunnel of this very world has a code to show.
        String code = open && state == HostTunnel.State.READY ? HostTunnel.code() : null;
        shownCode = code;
        shownRevision = revision;

        String title = !open ? (state == HostTunnel.State.FAILED ? "P2P didn't open" : "Your world isn't open to P2P")
                : state == HostTunnel.State.READY ? "Your world is open to friends" : "Opening your world to P2P…";
        addRenderableWidget(centered(Component.literal(title).withStyle(s -> s.withBold(true)), x, y, w, 1));
        y += LINE + GAP;

        MutableComponent status = switch (state) {
            case READY -> coloured("● Ready · " + HostPeers.summary(HostTunnel.players()), GREEN);
            case STARTING -> coloured("● Starting… this takes a few seconds", YELLOW);
            case FAILED -> coloured("● " + (HostTunnel.detail().isBlank() ? "Failed" : HostTunnel.detail()), RED);
            case STOPPED -> coloured("● Closed", GREY);
        };
        addRenderableWidget(centered(status, x, y, w, 2));
        y += 2 * LINE + GAP;

        boolean hidden = ClientUi.prefs().hideCode();
        Component codeText;
        if (code == null) {
            codeText = coloured(open ? "The code appears here in a few seconds." : "Open to P2P from the pause menu.", GREY);
        } else if (hidden) {
            codeText = coloured("Code hidden (streaming). Copy still works.", GREY);
        } else {
            codeText = Component.literal(wrap(code)).withStyle(s -> s.withColor(YELLOW).withBold(true));
        }
        addRenderableWidget(centered(codeText, x, y, w, 3));
        y += 3 * LINE + GAP;

        int half = (w - GAP) / 2;
        Button copy = Button.builder(Component.literal("Copy code"), b -> copy()).bounds(x, y, half, ROW).build();
        copy.active = code != null;
        addRenderableWidget(copy);
        addRenderableWidget(Button.builder(Component.literal(hidden ? "Show code" : "Hide code (streaming)"), b -> {
            ClientUi.prefs().hideCode(!ClientUi.prefs().hideCode());
            rebuildWidgets();
        }).bounds(x + half + GAP, y, half, ROW).build());
        y += ROW + GAP + 2;
        if (ClientUi.prefs().saveFailed()) {
            addRenderableWidget(centered(coloured("Couldn't save this setting: it lasts until you quit.", GREY), x, y, w, 1));
            y += LINE + 2;
        }

        addRenderableWidget(new MultiLineTextWidget(x, y, Component.literal(
                "Send it only to friends you want in. They need P2P Join too, then: Multiplayer > Join by code > paste > Join.")
                .append(coloured("\nAnyone with the code can join. It's new each time you open the world.", GREY)), font)
                .setMaxWidth(w).setMaxRows(4));
        y += 4 * LINE + GAP;

        List<HostPeers.Peer> friends = HostTunnel.players();
        if (!friends.isEmpty()) {
            addRenderableWidget(new StringWidget(x, y, w, LINE, coloured("Friends", GREY), font));
            y += LINE + 2;
            int room = Math.max(1, (height - y - ROW - 2 * GAP) / LINE);
            int n = Math.min(Math.min(MAX_FRIENDS_SHOWN, room), friends.size());
            for (int i = 0; i < n; i++) {
                HostPeers.Peer p = friends.get(i);
                String line = (i == n - 1 && friends.size() > n) ? "…and " + (friends.size() - i) + " more"
                        : "● " + p.player() + " · " + p.pathText();
                int colour = "relay".equals(p.path()) ? ORANGE : "direct".equals(p.path()) ? GREEN : GREY;
                addRenderableWidget(new StringWidget(x, y, w, LINE, coloured(line, colour), font));
                y += LINE;
            }
        }

        int bottom = Math.min(height - ROW - GAP, Math.max(y + GAP, height / 2 + 100));
        addRenderableWidget(Button.builder(Component.literal("Done"), b -> onClose()).bounds(x, bottom, half, ROW).build());
        Button close = Button.builder(Component.literal("Close to P2P"), b -> {
            HostTunnel.closeWorld(server());
            onClose();
        }).bounds(x + half + GAP, bottom, half, ROW).build();
        close.active = open;
        addRenderableWidget(close);
    }

    /** Follow the tunnel: rebuild when what we'd show has changed. */
    @Override
    public void tick() {
        if (!view().equals(shown)) {
            rebuildWidgets();
        }
    }

    @Override
    public void onClose() {
        Minecraft mc = minecraft;
        mc.setScreen(parent);
    }

    @Override
    public boolean isPauseScreen() {
        return false; // friends keep playing while the host reads this
    }

    private String view() {
        IntegratedServer s = server();
        StringBuilder v = new StringBuilder().append(HostTunnel.state()).append('|').append(HostTunnel.detail())
                .append('|').append(HostTunnel.codeRevision()).append('|').append(s != null && HostTunnel.isOpenWorld(s))
                .append('|').append(ClientUi.prefs().hideCode()).append(ClientUi.prefs().saveFailed());
        for (HostPeers.Peer p : HostTunnel.players()) {
            v.append('|').append(p.player()).append(p.pathText());
        }
        return v.toString();
    }

    private void copy() {
        String code = shownCode;
        if (code != null && shownRevision == HostTunnel.codeRevision()) {
            minecraft.keyboardHandler.setClipboard(code);
            Toasts.news("Code copied", "Send it only to friends you want in.");
        } else {
            rebuildWidgets(); // the code changed since this was drawn: show the current one first
        }
    }

    private static IntegratedServer server() {
        return Minecraft.getInstance().getSingleplayerServer();
    }

    /** Text centred in the panel: the widget is as wide as its text, so it is placed by its width. */
    private MultiLineTextWidget centered(Component c, int x, int y, int w, int rows) {
        MultiLineTextWidget t = new MultiLineTextWidget(x, y, c, font).setMaxWidth(w).setMaxRows(rows).setCentered(true);
        t.setX(x + (w - t.getWidth()) / 2);
        return t;
    }

    private static MutableComponent coloured(String text, int rgb) {
        return Component.literal(text).withStyle(s -> s.withColor(rgb));
    }

    /** The code on three lines, so it can be read out or checked by eye. */
    static String wrap(String code) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < code.length(); i += CODE_LINE) {
            if (i > 0) {
                out.append('\n');
            }
            out.append(code, i, Math.min(code.length(), i + CODE_LINE));
        }
        return out.toString();
    }
}
