package net.martipops.p2pjoin.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.network.chat.Component;

/** P2P news as toasts, not chat. Safe from any thread. The join code is never put in one. */
public final class Toasts {
    private static final long NEWS_MS = 6_000;
    private static final long HINT_MS = 12_000;
    /** One toast per kind: a newer one replaces an older one still on screen. */
    private static final SystemToast.SystemToastId NEWS = new SystemToast.SystemToastId(NEWS_MS);
    private static final SystemToast.SystemToastId HINT = new SystemToast.SystemToastId(HINT_MS);

    private Toasts() {}

    public static void news(String title, String body) {
        show(NEWS, title, body);
    }

    public static void hint(String title, String body) {
        show(HINT, title, body);
    }

    private static void show(SystemToast.SystemToastId id, String title, String body) {
        Minecraft mc = Minecraft.getInstance();
        mc.execute(() -> SystemToast.addOrUpdate(
                //? if >=26.3 {
                /*mc.gui.toastManager(),
                *///?} else {
                mc.getToastManager(),
                //?}
                id, Component.literal(title), body == null || body.isBlank() ? null : Component.literal(body)));
    }
}
