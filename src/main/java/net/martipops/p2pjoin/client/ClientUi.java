package net.martipops.p2pjoin.client;

import java.util.ArrayList;
import java.util.List;
import net.martipops.p2pjoin.Platform;
import net.martipops.p2pjoin.core.ClientPrefs;
import net.martipops.p2pjoin.server.HostTunnel;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;

/** The client's UI entry points, called from each loader's client init and screen-init event. */
public final class ClientUi {
    private static ClientPrefs prefs;

    private ClientUi() {}

    /** Client start: P2P news for the host goes to toasts. */
    public static void init() {
        HostTunnel.setNotifier(Toasts::news);
    }

    /** The client's own settings (hide code, hints shown), loaded on first use. */
    public static synchronized ClientPrefs prefs() {
        if (prefs == null) {
            prefs = ClientPrefs.load(Platform.get().gameDir().resolve("config").resolve(ClientPrefs.FILE));
        }
        return prefs;
    }

    /**
     * Dev runs only (scripts/join-test.sh): P2PJOIN_JOIN_VIA=screen joins P2PJOIN_JOIN_CODE through the
     * Join by code screen once the title screen is up, as a player would. Never in production.
     */
    private static String devJoin = net.martipops.p2pjoin.Platform.get().isProduction()
            || !"screen".equals(System.getenv("P2PJOIN_JOIN_VIA")) ? null : System.getenv("P2PJOIN_JOIN_CODE");

    /** The screen showing now (a field up to 26.1.2, on the Gui from 26.3). */
    public static Screen currentScreen() {
        net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
        //? if >=26.3 {
        /*return mc.gui.screen();
        *///?} else {
        return mc.screen;
        //?}
    }

    /** After a screen's init: our buttons for it (none for most screens), and a first-run hint. */
    public static List<AbstractWidget> buttons(Screen screen, Iterable<? extends GuiEventListener> widgets) {
        List<AbstractWidget> out = new ArrayList<>();
        if (devJoin != null && screen instanceof net.minecraft.client.gui.screens.TitleScreen) {
            String code = devJoin;
            devJoin = null;
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
            mc.execute(() -> {
                JoinByCodeScreen s = new JoinByCodeScreen(screen);
                mc.setScreen(s);
                s.devJoin(code);
            });
        }
        AbstractWidget pause = OpenToP2P.pauseButton(screen, widgets);
        if (pause != null) {
            out.add(pause);
            if (prefs().firstHostHint()) {
                Toasts.hint("Play with friends anywhere", "Open to P2P, then send them the code. No port forwarding.");
            }
        }
        AbstractWidget join = JoinByCodeScreen.multiplayerButton(screen);
        if (join != null) {
            out.add(join);
            if (prefs().firstJoinHint()) {
                Toasts.hint("Got a code from a friend?", "Click Join by code, top right.");
            }
        }
        return out;
    }
}
