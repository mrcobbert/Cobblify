package com.bedwarsqol.mixin;

import com.bedwarsqol.rewind.watch.RewindPlayback;
import net.minecraft.client.LoadingScreenRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * {@code Minecraft.loadWorld} draws vanilla's dirt loading screen and presents it at once ({@code displayLoadingString},
 * then {@code setLoadingProgress}, then {@code updateDisplay}). While Rewind rebuilds a recording's world behind the
 * last picture that would flash over it, so it is not drawn then; everywhere else vanilla runs.
 */
@Mixin(LoadingScreenRenderer.class)
public abstract class LoadingScreenRendererRewindMixin {

    @Inject(method = "setLoadingProgress", at = @At("HEAD"), cancellable = true, require = 1)
    private void bedwarsqol$rewindKeepPicture(int progress, CallbackInfo ci) {
        if (RewindPlayback.holding()) ci.cancel();
    }
}
