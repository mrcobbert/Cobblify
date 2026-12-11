package com.bedwarsqol.feature.practice;

import com.bedwarsqol.BedwarsQol;
import com.bedwarsqol.config.ClientSettings;
import net.minecraft.client.Minecraft;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.server.integrated.IntegratedServer;
import net.minecraft.util.Vec3;

import java.util.UUID;

/**
 * The "Place Practice Dummy" key (default V): places the dummy where the crosshair points, moves it there when it
 * exists, removes it when aimed at ({@link PracticeDummies#onKey}). Polled once per client tick; a press with a
 * screen open, outside singleplayer or with Practice off does nothing. The client leaves its eye position and look
 * for the integrated server thread, which owns the dummy and takes the press on its next player tick.
 */
public final class PracticeKey {

    private final KeyBinding keyBinding;

    public PracticeKey(KeyBinding keyBinding) {
        this.keyBinding = keyBinding;
    }

    public void onClientTick() {
        if (keyBinding == null) return;
        boolean pressed = false;
        while (keyBinding.isPressed()) pressed = true;
        if (!pressed) return;
        ClientSettings c = BedwarsQol.config;
        if (c == null || !c.clutchPractice) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null || mc.currentScreen != null || !mc.isSingleplayer()) return;
        IntegratedServer server = mc.getIntegratedServer();
        if (server == null) return;
        UUID id = mc.thePlayer.getUniqueID();
        Vec3 eye = mc.thePlayer.getPositionEyes(1.0F);
        Vec3 look = mc.thePlayer.getLook(1.0F);
        PracticeDummies.press(server, id, eye, look);
    }
}
