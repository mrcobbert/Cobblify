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
    private static Method manager;
    private static Method needsUpdate;
    private static Method builder;
    private static Method queueEmpty;
    private static Method busy;
    private static boolean idleUnknown;

    private ArgentumTerrain() {
    }

    /** True when complete, false while sections are built, null when it cannot be asked. */
    static Boolean ready() {
        try {
            Object renderer = renderer();
            return renderer == null ? null : (Boolean) complete.invoke(renderer);
        } catch (Throwable t) {
            instance = null;
            return null;
        }
    }

    /**
     * True when no section waits to be built, none is being built and what is seen need not be looked for again; false
     * while there is any of that, null when it cannot be asked.
     */
    static Boolean idle() {
        try {
            Object renderer = idleUnknown ? null : renderer();
            if (renderer == null) {
                return null;
            }
            if (busy == null) {
                manager = renderer.getClass().getMethod("getRenderSectionManager");
                needsUpdate = manager.getReturnType().getMethod("needsUpdate");
                builder = manager.getReturnType().getMethod("getBuilder");
                queueEmpty = builder.getReturnType().getMethod("isBuildQueueEmpty");
                busy = builder.getReturnType().getMethod("getBusyThreadCount");
            }
            Object m = manager.invoke(renderer);
            Object b = builder.invoke(m);
            return (Boolean) queueEmpty.invoke(b) && (Integer) busy.invoke(b) == 0 && !(Boolean) needsUpdate.invoke(m);
        } catch (Throwable t) {
            idleUnknown = true;
            return null;
        }
    }

    private static Object renderer() throws ReflectiveOperationException {
        if (!looked) {
            looked = true;
            Class<?> c = Class.forName(RENDERER);
            Method i = c.getMethod("instanceNullable");
            complete = c.getMethod("isTerrainRenderComplete");
            instance = i;
        }
        return instance == null ? null : instance.invoke(null);
    }
}
