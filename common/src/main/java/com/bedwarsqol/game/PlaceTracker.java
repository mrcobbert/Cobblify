package com.bedwarsqol.game;

import com.bedwarsqol.feature.HypixelLocationCodec;

/**
 * The current {@link GamePlace}, from the Hypixel Mod API location events. A place is valid only for the world object
 * it arrived in: a tick with any other world (a server switch, leaving the server) resets it to
 * {@link GamePlace#NONE}, and so does a {@link #current(Object)} read with any other world, which covers the window
 * between a world switch and the end-of-tick {@link #onTick}. A stale place never outlives its world. A null location (an error frame, a version we do
 * not speak, a malformed payload) changes nothing. Pure; the client thread feeds and reads it.
 */
public final class PlaceTracker {

    private Object world;
    private GamePlace current = GamePlace.NONE;

    /** A decoded location event, observed while {@code world} was the client world. Null is ignored. */
    public void onLocation(Object world, HypixelLocationCodec.Location loc) {
        if (loc == null) return;
        this.world = world;
        current = GamePlace.of(loc);
    }

    /** Per tick, with the client's current world (null when there is none). */
    public void onTick(Object currentWorld) {
        if (currentWorld != world) current = GamePlace.NONE;
        world = currentWorld;
    }

    /**
     * The place as of the last tick or location, not checked against a world; never null. Client code reads
     * {@link #current(Object)}, since a world switch is seen here only at the next tick.
     */
    public GamePlace current() {
        return current;
    }

    /**
     * The place for {@code world}, the client's world now: {@link GamePlace#NONE} unless the place arrived in exactly
     * that world object. A read with another world (or none) drops the old place for good, as {@link #onTick} would;
     * never null.
     */
    public GamePlace current(Object world) {
        if (world == null || world != this.world) {
            current = GamePlace.NONE;
            this.world = world;
        }
        return current;
    }
}
