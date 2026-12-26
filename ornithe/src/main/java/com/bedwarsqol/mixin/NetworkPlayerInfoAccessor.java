package com.bedwarsqol.mixin;

import net.minecraft.client.network.NetworkPlayerInfo;
import net.minecraft.util.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * A tab entry's loaded textures. A Rewind jump back makes the tab entries again and hands them the skins that were
 * loaded already. Only {@code KeptWorld} uses it.
 */
@Mixin(NetworkPlayerInfo.class)
public interface NetworkPlayerInfoAccessor {

    @Accessor("playerTexturesLoaded")
    void bedwarsqol$setPlayerTexturesLoaded(boolean loaded);

    @Accessor("locationSkin")
    void bedwarsqol$setLocationSkin(ResourceLocation skin);

    @Accessor("locationCape")
    void bedwarsqol$setLocationCape(ResourceLocation cape);

    @Accessor("skinType")
    void bedwarsqol$setSkinType(String type);
}
