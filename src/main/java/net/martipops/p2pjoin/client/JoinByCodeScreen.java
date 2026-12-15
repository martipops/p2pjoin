package net.martipops.p2pjoin.client;

import net.martipops.p2pjoin.P2PJoin;
import net.martipops.p2pjoin.core.JoinCheck;
import net.martipops.p2pjoin.core.JoinCode;
import net.martipops.p2pjoin.core.JoinProblem;
import net.martipops.p2pjoin.core.LogSafe;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.MultiLineTextWidget;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

/**
 * Multiplayer > Join by code: one box to paste the code into (forgiving about how it was copied), a
 * live check, and Join. Join first reaches the host through the tunnel, so a failure is explained here
 * in plain words with what to do, rather than as a bare "connection lost". Then Minecraft connects as
 * usual, through the same tunnel. Widgets only, so it is the same on every version.
 */
public final class JoinByCodeScreen extends Screen {
    private static final int WIDTH = 300;
    private static final int ROW = 20;
    private static final int GAP = 4;
    private static final int LINE = 11;
    private static final int PASTE_WIDTH = 50;
    /** Room for a code with words around it (a pasted chat message), not a whole document. */
    private static final int MAX_INPUT = 512;
    private static final int CORNER_BUTTON_WIDTH = 90;

    private static final int GREEN = 0x55FF55;
    private static final int YELLOW = 0xFFFF55;
    private static final int RED = 0xFF7777;
    private static final int GREY = 0xAAAAAA;

    private final Screen parent;
    private EditBox box;
    private Button join;
    private MultiLineTextWidget feedback;
    private String typed = "";
    /** A failure from the last Join, shown until the box changes. */
    private JoinProblem.Plain problem;
    private volatile boolean busy;
    /** Bumped by each Join and each edit: a check's result is used only if nothing changed since it began. */
    private int attempts;
    private Button paste;
    private int panelX;
    private int panelW;

    public JoinByCodeScreen(Screen parent) {
        super(Component.literal("Join by code"));
        this.parent = parent;
    }

    /** The Join by code button for the top-right corner of the multiplayer screen, or null for other screens. */
    public static AbstractWidget multiplayerButton(Screen screen) {
        if (!(screen instanceof JoinMultiplayerScreen)) {
            return null;
        }
        return Button.builder(Component.literal("Join by code"), b -> {
            Minecraft mc = Minecraft.getInstance();
            mc.setScreen(new JoinByCodeScreen(screen));
        })
                .bounds(screen.width - CORNER_BUTTON_WIDTH - GAP, GAP, CORNER_BUTTON_WIDTH, ROW)
                .build();
    }

    @Override
    protected void init() {
        panelW = Math.min(WIDTH, width - 2 * GAP);
        panelX = (width - panelW) / 2;
        int y = Math.max(GAP, height / 2 - 70);
        MultiLineTextWidget title = new MultiLineTextWidget(panelX, y,
                Component.literal("Join by code").withStyle(s -> s.withBold(true)), font).setCentered(true);
        title.setX(panelX + (panelW - title.getWidth()) / 2);
        addRenderableWidget(title);
        y += LINE + 2 * GAP;
        addRenderableWidget(new MultiLineTextWidget(panelX, y, Component.literal("Paste the code your friend sent you"), font)
                .setMaxWidth(panelW));
        y += LINE + 2;

        box = new EditBox(font, panelX, y, panelW - PASTE_WIDTH - GAP, ROW, Component.literal("Join code"));
        box.setMaxLength(MAX_INPUT);
        box.setHint(Component.literal("the code from your friend").withStyle(s -> s.withColor(GREY)));
        box.setValue(typed);
        box.setResponder(v -> {
            typed = v;
            problem = null;
            attempts++; // a check still running is for the old text
            refresh();
        });
        addRenderableWidget(box);
        setInitialFocus(box);
        paste = addRenderableWidget(Button.builder(Component.literal("Paste"), b -> {
            String clip = minecraft.keyboardHandler.getClipboard();
            box.setValue(clip.length() > MAX_INPUT ? clip.substring(0, MAX_INPUT) : clip);
        }).bounds(panelX + panelW - PASTE_WIDTH, y, PASTE_WIDTH, ROW).build());
        y += ROW + GAP;

        feedback = new MultiLineTextWidget(panelX, y, Component.empty(), font).setMaxWidth(panelW).setMaxRows(4);
        addRenderableWidget(feedback);
        y += 4 * LINE + GAP;

        int half = (panelW - GAP) / 2;
        join = Button.builder(Component.literal("Join"), b -> join()).bounds(panelX, y, half, ROW).build();
        addRenderableWidget(join);
        addRenderableWidget(Button.builder(Component.literal("Cancel"), b -> onClose())
                .bounds(panelX + half + GAP, y, half, ROW).build());
        refresh();
    }

    private void refresh() {
        if (feedback == null) {
            return;
        }
        JoinCode.Check check = JoinCode.check(typed);
        MutableComponent text;
        if (busy) {
            text = coloured("Connecting to your friend's world…", YELLOW)
                    .append(coloured("\nThis can take a few seconds.", GREY));
        } else if (problem != null) {
            text = coloured(problem.what(), RED).append(Component.literal("\n" + problem.todo()));
        } else if (check == JoinCode.Check.OK) {
            text = coloured(JoinProblem.of(check).what(), GREEN);
        } else {
            JoinProblem.Plain p = JoinProblem.of(check);
            text = check == JoinCode.Check.EMPTY ? coloured(p.what() + "\n" + p.todo(), GREY)
                    : coloured(p.what(), RED).append(Component.literal("\n" + p.todo()));
        }
        feedback.setMessage(text);
        join.active = !busy && check == JoinCode.Check.OK;
        // While checking, the box and Paste are frozen: the result belongs to the code being checked.
        box.setEditable(!busy);
        paste.active = !busy;
    }

    /** Dev only (see ClientUi): type {@code code} and press Join. */
    void devJoin(String code) {
        box.setValue(code);
        join();
    }

    private void join() {
        String code = JoinCode.findIn(typed);
        if (code == null || busy) {
            return;
        }
        busy = true;
        int attempt = ++attempts;
        refresh();
        Thread.ofVirtual().name("p2pjoin-join-check").start(() -> {
            // Minecraft's address checks first (no helper starts for a blocked server), then the probe.
            net.minecraft.client.multiplayer.resolver.AddressCheck check = AddressPolicy.check();
            ServerAddress address = ServerAddress.parseString(code);
            JoinCheck.Outcome outcome = JoinCheck.run(code, AddressPolicy.names(check, address), JoinTunnels::addressFor,
                    AddressPolicy.local(check), JoinTunnels::probe);
            if (outcome instanceof JoinCheck.Outcome.Failed f) {
                P2PJoin.LOG.info("Join by code ({}): {}", JoinCode.shortId(code), LogSafe.text(f.message()));
            }
            Minecraft mc = minecraft;
            mc.execute(() -> {
                busy = false;
                if (ClientUi.currentScreen() != this || attempt != attempts) {
                    refresh();
                    return; // left the screen, or the box changed: this result is for another code
                }
                switch (outcome) {
                    case JoinCheck.Outcome.Blocked b -> problem = JoinProblem.blocked();
                    case JoinCheck.Outcome.Failed f -> problem = JoinProblem.of(f.message());
                    case JoinCheck.Outcome.Reached r -> {
                        P2PJoin.LOG.info("Join by code ({}): reached the host, connecting", JoinCode.shortId(code));
                        // The server entry never holds the code: vanilla copies its address into the Quick Play
                        // log and into player reports. Only the address being resolved carries the code.
                        ServerData data = new ServerData("P2P world", "P2P " + JoinCode.shortId(code), ServerData.Type.OTHER);
                        ConnectScreen.startConnecting(parent, mc, address, data, false, null);
                        return;
                    }
                }
                refresh();
            });
        });
    }

    @Override
    public boolean keyPressed(net.minecraft.client.input.KeyEvent event) {
        if ((event.key() == com.mojang.blaze3d.platform.InputConstants.KEY_RETURN || event.key() == com.mojang.blaze3d.platform.InputConstants.KEY_NUMPADENTER)
                && join != null && join.active) {
            join();
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public void onClose() {
        Minecraft mc = minecraft;
        mc.setScreen(parent);
    }

    private static MutableComponent coloured(String text, int rgb) {
        return Component.literal(text).withStyle(s -> s.withColor(rgb));
    }
}
