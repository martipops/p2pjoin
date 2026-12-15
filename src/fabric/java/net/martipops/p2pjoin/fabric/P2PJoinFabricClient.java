package net.martipops.p2pjoin.fabric;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.martipops.p2pjoin.client.OpenToP2P;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import java.util.List;

/** Fabric client entry point: the "Open to P2P" button on a singleplayer world's pause menu. */
public final class P2PJoinFabricClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        ScreenEvents.AFTER_INIT.register((client, screen, width, height) -> {
            List<AbstractWidget> widgets = Screens.getWidgets(screen);
            Button b = OpenToP2P.pauseButton(screen, widgets);
            if (b != null) {
                widgets.add(b);
            }
        });
    }
}
