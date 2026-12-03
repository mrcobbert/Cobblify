package com.bedwarsqol.mixin;

import com.bedwarsqol.feature.NametagOptions;
import com.bedwarsqol.ornithe.ModEvents;
import com.bedwarsqol.ornithe.NametagRenderEvent;
import net.minecraft.client.renderer.entity.RendererLivingEntity;
import net.minecraft.entity.EntityLivingBase;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Posts {@link ModEvents#NAMETAG_POST} at the end of {@code RendererLivingEntity.renderName}, where
 * Forge posts {@code RenderLivingEvent.Specials.Post} (also when vanilla drew no name). Own Nametag: answers
 * {@code canRenderName} for the local player, the one check that keeps vanilla from drawing your own tag.
 */
@Mixin(RendererLivingEntity.class)
public abstract class RendererLivingEntityMixin {

    @Inject(method = "renderName(Lnet/minecraft/entity/EntityLivingBase;DDD)V", at = @At("RETURN"), require = 1)
    private void bedwarsqol$nametagPost(EntityLivingBase entity, double x, double y, double z, CallbackInfo ci) {
        ModEvents.post(ModEvents.NAMETAG_POST, new NametagRenderEvent(entity, x, y, z));
    }

    @Inject(method = "canRenderName(Lnet/minecraft/entity/EntityLivingBase;)Z", at = @At("HEAD"), cancellable = true,
            require = 1)
    private void bedwarsqol$ownNametag(EntityLivingBase entity, CallbackInfoReturnable<Boolean> cir) {
        if (NametagOptions.showOwn(entity)) cir.setReturnValue(true);
    }
}
