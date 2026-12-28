package com.bedwarsqol.mixin;

import com.bedwarsqol.ornithe.ModEvents;
import net.minecraft.client.multiplayer.PlayerControllerMP;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Posts {@link ModEvents#ATTACK} as the player attacks an entity, before the packet is sent. Changes nothing. */
@Mixin(PlayerControllerMP.class)
public abstract class PlayerControllerMPAttackMixin {

    @Inject(method = "attackEntity", at = @At("HEAD"), require = 1)
    private void bedwarsqol$attack(EntityPlayer player, Entity target, CallbackInfo ci) {
        if (target != null) ModEvents.post(ModEvents.ATTACK, target);
    }
}
