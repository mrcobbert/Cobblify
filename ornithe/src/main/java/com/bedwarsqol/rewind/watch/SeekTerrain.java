package com.bedwarsqol.rewind.watch;

import com.bedwarsqol.rewind.export.RewindExport;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderGlobal;
import net.minecraft.client.renderer.culling.ICamera;
import net.minecraft.entity.Entity;
import net.minecraft.util.MathHelper;
import net.minecraft.world.World;

import java.util.concurrent.locks.LockSupport;

/**
 * Every picture of a seek has its terrain and entities: right after {@code renderWorldPass} set the terrain up, the
 * renderer's steps of the next frames are taken in the same frame ({@link TerrainSettle}). Argentum looks for what is
 * seen beside the frame and draws the result one frame later, so the first frame after a seek would show the sections
 * of the old camera, mostly sky, and only the entities in those. Vanilla draws what it finds, but looks past a section
 * only once it is built, so far ones would come in a little later.
 *
 * <p>Vanilla also leaves a chest or a sign in new terrain to the world's next tick, which a paused recording does not
 * have, so without {@link #blockEntities} it stayed away until Play.
 *
 * <p>Both renderers' steps are {@code updateChunks} (nothing in Argentum) and {@code setupTerrain}, as in vanilla's
 * frame. Client thread.
 */
public final class SeekTerrain {

    private static int landings;
    /** Vanilla marks what it has looked at with the frame's number (from 0 up), so each step needs one of its own. */
    private static int step = Integer.MIN_VALUE;
    /** The last landing's numbers, for cobdev. */
    private static String report = "";

    private SeekTerrain() {
    }

    /** After {@code setupTerrain}, with what it was given. */
    public static void afterSetup(RenderGlobal world, Entity viewer, double partial, ICamera camera,
                                  boolean spectator) {
        PlaybackSession s = RewindPlayback.session();
        boolean vanilla = !RewindExport.terrainLate();
        long capNs = TerrainSettle.capNs(s, landings, !vanilla);
        int chunks = Minecraft.getMinecraft().gameSettings.renderDistanceChunks + 1;
        if (capNs < 0) {
            if (vanilla && s.active() && !s.exporting() && s.ticks().paused()) {
                blockEntities(viewer.worldObj, viewer.posX, viewer.posZ, chunks);
            }
            return;
        }
        boolean landed = s.landings() != landings;
        landings = s.landings();
        long start = System.nanoTime();
        int steps = TerrainSettle.run(new TerrainSettle.Renderer() {
            @Override
            public void step() {
                if (vanilla) {
                    blockEntities(viewer.worldObj, viewer.posX, viewer.posZ, chunks);
                }
                world.updateChunks(System.nanoTime() + 1_000_000L);
                world.setupTerrain(viewer, partial, camera, step++, spectator);
            }

            @Override
            public Boolean idle() {
                return RewindExport.terrainIdle();
            }

            @Override
            public void rest() {
                LockSupport.parkNanos(100_000L);
            }

            @Override
            public long nanoTime() {
                return System.nanoTime();
            }
        }, capNs);
        if (landed) {
            report = "steps=" + steps + " us=" + (System.nanoTime() - start) / 1000L + " idle="
                    + RewindExport.terrainIdle();
        }
    }

    /** The part of a chunk's tick ({@code func_150804_b}) that makes what the section builder asked it for. */
    static void blockEntities(World world, double x, double z, int chunks) {
        int cx = MathHelper.floor_double(x) >> 4;
        int cz = MathHelper.floor_double(z) >> 4;
        for (int i = cx - chunks; i <= cx + chunks; i++) {
            for (int j = cz - chunks; j <= cz + chunks; j++) {
                world.getChunkFromChunkCoords(i, j).m_32497923(true);
            }
        }
    }
}
