package com.bedwarsqol.mixin;

import net.minecraft.entity.player.EntityPlayerMP;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Practice dummy: a fresh {@code EntityPlayerMP} refuses every hit for its first 60 ticks
 * ({@code respawnInvulnerabilityTicks}, private); the dummy starts with it at zero so the first hit lands.
 */
@Mixin(EntityPlayerMP.class)
public interface EntityPlayerMPAccessor {

    @Accessor("respawnInvulnerabilityTicks")
    void bedwarsqol$setRespawnInvulnerabilityTicks(int ticks);
}
