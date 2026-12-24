package com.bedwarsqol.rewind.export;

import java.lang.reflect.Method;

/**
 * Argentum's terrain-readiness signal: it replaces vanilla's chunk building, so {@link VanillaChunkQueues} says nothing
 * with it. Its world renderer's public {@code isTerrainRenderComplete()} is true when no section waits to be built.
 * Looked up by name, as Argentum is not a dependency; without it there is no signal. Game thread.
 */
final class ArgentumTerrain {

    private static final String RENDERER = "dev.rdh.argentum.impl.render.terrain.ArgentumWorldRenderer";

    private static boolean looked;
    private static Method instance;
    private static Method complete;

    private ArgentumTerrain() {
    }

    /** True when complete, false while sections are built, null when it cannot be asked. */
    static Boolean ready() {
        try {
            if (!looked) {
                looked = true;
                Class<?> c = Class.forName(RENDERER);
                Method i = c.getMethod("instanceNullable");
                complete = c.getMethod("isTerrainRenderComplete");
                instance = i;
            }
            Object renderer = instance == null ? null : instance.invoke(null);
            return renderer == null ? null : (Boolean) complete.invoke(renderer);
        } catch (Throwable t) {
            instance = null;
            return null;
        }
    }
}
