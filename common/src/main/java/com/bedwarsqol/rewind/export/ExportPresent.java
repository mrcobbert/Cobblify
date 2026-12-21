package com.bedwarsqol.rewind.export;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Where an export's window picture goes and in what order a pass of the game loop does its work, so the picture (the
 * preview and the panel with its filling key, or the spike's black clear) is seen whatever presents the game and is
 * never in the file.
 *
 * <p>The picture is drawn into what the game presents. With framebuffers on that is the main framebuffer
 * ({@link Surface#MAIN}): vanilla draws it into the window and swaps, and a presenter that skips the window's back
 * buffer (Slipstream on macOS) takes it from there too, both right after {@code updateCameraAndRender} returns. With
 * framebuffers off the game draws straight into the window ({@link Surface#WINDOW}) and the picture follows at
 * {@code updateDisplay}. Every read-back of a pass comes before its picture. Pure.
 */
public final class ExportPresent {

    /** What the game presents, and so where the picture is drawn. */
    public enum Surface {
        /** The main framebuffer (framebuffers on). */
        MAIN,
        /** The window's back buffer (framebuffers off). */
        WINDOW
    }

    /** The two places a pass can do this work. */
    public enum Hook {
        /** {@code runGameLoop}, right after {@code updateCameraAndRender} returned. */
        AFTER_RENDER,
        /** {@code Minecraft.updateDisplay} HEAD. */
        DISPLAY
    }

    /** One piece of work. The reads happen only on a pass that drew an export frame; the picture on every pass. */
    public enum Step {
        /** The OWN route's read-back of its own framebuffer (then the frame's sizes and screen are put back). */
        READ_OWN,
        /** The WINDOW route's read-back of the main framebuffer. */
        READ_MAIN,
        /** The WINDOW route's read-back of the window's back buffer. */
        READ_WINDOW,
        /** The window picture, into the surface. */
        PICTURE
    }

    private static final List<Step> NONE = Collections.emptyList();

    private ExportPresent() {
    }

    /** The surface the game presents. */
    public static Surface surface(boolean framebuffersOn) {
        return framebuffersOn ? Surface.MAIN : Surface.WINDOW;
    }

    /** The work of {@code hook}, in order, for an export on {@code route} presented from {@code surface}. */
    public static List<Step> steps(Hook hook, RenderRoute.Route route, Surface surface) {
        boolean window = route == RenderRoute.Route.WINDOW;
        if (surface == Surface.MAIN) {
            return hook == Hook.AFTER_RENDER
                    ? Arrays.asList(window ? Step.READ_MAIN : Step.READ_OWN, Step.PICTURE)
                    : NONE;
        }
        if (hook == Hook.AFTER_RENDER) {
            return window ? NONE : Collections.singletonList(Step.READ_OWN);
        }
        return window ? Arrays.asList(Step.READ_WINDOW, Step.PICTURE) : Collections.singletonList(Step.PICTURE);
    }

    /** The hook whose steps end a pass (the frame is no longer being drawn after it). */
    public static Hook last(Surface surface) {
        return surface == Surface.MAIN ? Hook.AFTER_RENDER : Hook.DISPLAY;
    }

    /**
     * The surface's colour is cleared before the frame is drawn: the WINDOW route reads the surface the last pass's
     * picture was drawn into, so nothing of that picture may survive a frame that does not cover it.
     */
    public static boolean clearsBeforeFrame(RenderRoute.Route route, Surface surface) {
        return route == RenderRoute.Route.WINDOW && surface == Surface.MAIN;
    }
}
