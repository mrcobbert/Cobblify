package com.bedwarsqol.rewind.watch;

import com.bedwarsqol.mixin.NetworkPlayerInfoAccessor;
import com.google.common.collect.Iterables;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.AbstractClientPlayer;
import net.minecraft.client.network.NetworkPlayerInfo;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.scoreboard.Scoreboard;
import net.minecraft.util.ResourceLocation;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;

/**
 * A jump back in the world that is up ({@link PlaybackSession}, {@link WorldHistory}): {@link #begin} forgets what no
 * packet undoes, then the recorded packets still in force go through the new {@link PlaybackSink}. The world object
 * stays, so the renderer keeps its chunk meshes and rebuilds only what those packets change.
 *
 * <p>The tab entries are made again from the packets, and vanilla loads an entry's skin when it is first drawn. The
 * skins already loaded are handed to the new entries of the same profile, so nobody turns into the default skin for a
 * moment. Client thread.
 */
final class KeptWorld {

    /** A tab entry's loaded textures. */
    private static final class Skin {
        final ResourceLocation skin;
        final ResourceLocation cape;
        final String type;

        Skin(ResourceLocation skin, ResourceLocation cape, String type) {
            this.skin = skin;
            this.cape = cape;
            this.type = type;
        }
    }

    private final Map<String, Skin> skins = new HashMap<String, Skin>();

    private KeptWorld() {
    }

    /** Clears sounds, particles, scoreboard and tab list; the sink for the packets that follow. */
    static PlaybackSink begin(Minecraft mc, PlaybackConnection connection) {
        KeptWorld kept = new KeptWorld();
        Collection<NetworkPlayerInfo> tab = connection.handler().getPlayerInfoMap();
        for (NetworkPlayerInfo info : tab) {
            if (info.hasLocationSkin()) {
                kept.skins.put(key(info.getGameProfile()),
                        new Skin(info.getLocationSkin(), info.getLocationCape(), info.getSkinType()));
            }
        }
        for (EntityPlayer p : mc.theWorld.playerEntities) { // also those no longer in the tab list
            if (p instanceof AbstractClientPlayer && ((AbstractClientPlayer) p).hasSkin()) {
                AbstractClientPlayer c = (AbstractClientPlayer) p;
                kept.skins.put(key(c.getGameProfile()),
                        new Skin(c.getLocationSkin(), c.getLocationCape(), c.getSkinType()));
            }
        }
        mc.getSoundHandler().stopSounds();
        mc.effectRenderer.clearEffects(mc.theWorld);
        mc.theWorld.weatherEffects.clear();
        mc.theWorld.setWorldScoreboard(new Scoreboard());
        tab.clear();
        return new PlaybackSink(mc, connection, kept);
    }

    private static String key(GameProfile p) {
        Property textures = Iterables.getFirst(p.getProperties().get("textures"), null);
        return p.getId() + " " + (textures == null ? "" : textures.getValue());
    }

    /** A player just spawned again: it takes its tab entry now, which a later packet may remove. */
    void dress(Entity e) {
        if (e instanceof AbstractClientPlayer) {
            NetworkPlayerInfo info = Minecraft.getMinecraft().getNetHandler()
                    .getPlayerInfo(((AbstractClientPlayer) e).getGameProfile().getId());
            if (info != null) {
                dress(info);
            }
            ((AbstractClientPlayer) e).hasPlayerInfo();
        }
    }

    void dress(Collection<NetworkPlayerInfo> tab) {
        for (NetworkPlayerInfo info : tab) {
            dress(info);
        }
    }

    private void dress(NetworkPlayerInfo info) {
        Skin s = info.hasLocationSkin() ? null : skins.get(key(info.getGameProfile()));
        if (s != null && (Object) info instanceof NetworkPlayerInfoAccessor) {
            NetworkPlayerInfoAccessor a = (NetworkPlayerInfoAccessor) (Object) info;
            a.bedwarsqol$setPlayerTexturesLoaded(true);
            a.bedwarsqol$setLocationSkin(s.skin);
            a.bedwarsqol$setLocationCape(s.cape);
            a.bedwarsqol$setSkinType(s.type);
        }
    }
}
