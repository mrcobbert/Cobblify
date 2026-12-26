package com.bedwarsqol.rewind.watch;

import com.bedwarsqol.rewind.export.RewindExport;
import net.minecraft.client.renderer.RenderGlobal;
import net.minecraft.client.renderer.culling.ICamera;
import net.minecraft.entity.Entity;

import java.util.concurrent.locks.LockSupport;

/**
 * Every picture of a seek has its terrain and entities: right after {@code renderWorldPass} set the terrain up, the
 * renderer's steps of the next frames are taken in the same frame ({@link TerrainSettle}). Argentum looks for what is
 * seen beside the frame and draws the result one frame later, so the first frame after a seek would show the sections
 * of the old camera, mostly sky, and only the entities in those. Vanilla draws what it finds, but looks past a section
 * only once it is built, so far ones would come in a little later.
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
        long capNs = TerrainSettle.capNs(s, landings, RewindExport.terrainLate());
        if (capNs < 0) {
            return;
        }
        boolean landed = s.landings() != landings;
        landings = s.landings();
        long start = System.nanoTime();
        int steps = TerrainSettle.run(new TerrainSettle.Renderer() {
            @Override
            public void step() {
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
}
