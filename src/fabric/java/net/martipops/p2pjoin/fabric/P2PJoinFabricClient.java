package net.martipops.p2pjoin.fabric;

import java.util.List;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.martipops.p2pjoin.client.ClientUi;
import net.minecraft.client.gui.components.AbstractWidget;

/** Fabric client entry point: Open to P2P on the pause menu, Join by code on the multiplayer screen, toasts. */
public final class P2PJoinFabricClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        ClientUi.init();
        ScreenEvents.AFTER_INIT.register((client, screen, width, height) -> {
            List<AbstractWidget> widgets = Screens.getWidgets(screen);
            widgets.addAll(ClientUi.buttons(screen, List.copyOf(widgets)));
        });
    }
}
