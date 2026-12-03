package com.bedwarsqol.feature;

import com.bedwarsqol.BedwarsQol;
import com.bedwarsqol.config.ClientSettings;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.EntityLivingBase;

/**
 * Own Nametag for {@code RendererLivingEntityMixin}: reads the setting and the game state each time vanilla asks
 * whether to draw a name, and applies {@link NametagRules}.
 */
public final class NametagOptions {

    private NametagOptions() {
    }

    /** Whether {@code entity} is the local player and its own tag should be drawn now. */
    public static boolean showOwn(EntityLivingBase entity) {
        ClientSettings c = BedwarsQol.config;
        Minecraft mc = Minecraft.getMinecraft();
        if (c == null || mc == null || mc.thePlayer == null || entity != mc.thePlayer) return false;
        // The inventory screen draws the player with shadows off; the same test as OldAnimations' preview guard.
        boolean guiPreview = !mc.getRenderManager().isRenderShadow();
        return NametagRules.showOwn(c.ownNametag, mc.gameSettings.thirdPersonView != 0, Minecraft.isGuiEnabled(),
                entity.isInvisibleToPlayer(mc.thePlayer), entity.riddenByEntity != null, guiPreview);
    }
}
