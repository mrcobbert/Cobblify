package com.bedwarsqol.rewind.export;

import com.bedwarsqol.rewind.export.ExportPresent.Hook;
import com.bedwarsqol.rewind.export.ExportPresent.Step;
import com.bedwarsqol.rewind.export.ExportPresent.Surface;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * {@link ExportPresent}: the window picture goes into what the game presents (the main framebuffer when framebuffers
 * are on, so a presenter that never shows the window's back buffer shows it too), and every read-back of a pass comes
 * before the picture, so the picture is never in the file.
 */
public class ExportPresentTest {

    private static final RenderRoute.Route[] ROUTES = {RenderRoute.Route.OWN, RenderRoute.Route.WINDOW};

    /** One pass: the two hooks in the game loop's order. */
    private static List<Step> pass(RenderRoute.Route route, Surface surface) {
        List<Step> all = new ArrayList<Step>(ExportPresent.steps(Hook.AFTER_RENDER, route, surface));
        all.addAll(ExportPresent.steps(Hook.DISPLAY, route, surface));
        return all;
    }

    @Test
    public void framebuffersOnPresentTheMainFramebufferOffTheWindow() {
        assertEquals(Surface.MAIN, ExportPresent.surface(true));
        assertEquals(Surface.WINDOW, ExportPresent.surface(false));
    }

    @Test
    public void everyPassReadsOnceThenDrawsThePictureOnce() {
        for (RenderRoute.Route route : ROUTES) {
            for (Surface surface : Surface.values()) {
                List<Step> pass = pass(route, surface);
                String at = route + " " + surface + " " + pass;
                assertEquals(at, 2, pass.size());
                assertTrue(at, pass.get(0) != Step.PICTURE);
                assertEquals(at, Step.PICTURE, pass.get(1));
            }
        }
    }

    @Test
    public void onTheMainFramebufferEverythingHappensRightAfterTheFrame() {
        assertEquals(Arrays.asList(Step.READ_OWN, Step.PICTURE),
                ExportPresent.steps(Hook.AFTER_RENDER, RenderRoute.Route.OWN, Surface.MAIN));
        assertEquals(Arrays.asList(Step.READ_MAIN, Step.PICTURE),
                ExportPresent.steps(Hook.AFTER_RENDER, RenderRoute.Route.WINDOW, Surface.MAIN));
        for (RenderRoute.Route route : ROUTES) {
            assertEquals("nothing is drawn into the window's back buffer: a presenter may never show it",
                    Collections.<Step>emptyList(), ExportPresent.steps(Hook.DISPLAY, route, Surface.MAIN));
        }
        assertEquals(Hook.AFTER_RENDER, ExportPresent.last(Surface.MAIN));
    }

    @Test
    public void withFramebuffersOffTheWindowIsReadAndDrawnAtTheDisplayUpdate() {
        assertEquals(Collections.singletonList(Step.READ_OWN),
                ExportPresent.steps(Hook.AFTER_RENDER, RenderRoute.Route.OWN, Surface.WINDOW));
        assertEquals(Collections.singletonList(Step.PICTURE),
                ExportPresent.steps(Hook.DISPLAY, RenderRoute.Route.OWN, Surface.WINDOW));
        assertEquals(Collections.<Step>emptyList(),
                ExportPresent.steps(Hook.AFTER_RENDER, RenderRoute.Route.WINDOW, Surface.WINDOW));
        assertEquals(Arrays.asList(Step.READ_WINDOW, Step.PICTURE),
                ExportPresent.steps(Hook.DISPLAY, RenderRoute.Route.WINDOW, Surface.WINDOW));
        assertEquals(Hook.DISPLAY, ExportPresent.last(Surface.WINDOW));
    }

    @Test
    public void theWindowRouteNeverReadsABufferThePictureIsNotDrawnInto() {
        // the read and the picture share the surface, so the read sees the frame as presented, minus the picture
        assertEquals(Step.READ_MAIN, pass(RenderRoute.Route.WINDOW, Surface.MAIN).get(0));
        assertEquals(Step.READ_WINDOW, pass(RenderRoute.Route.WINDOW, Surface.WINDOW).get(0));
    }

    @Test
    public void onlyTheWindowRouteOnTheMainFramebufferClearsBeforeTheFrame() {
        assertTrue(ExportPresent.clearsBeforeFrame(RenderRoute.Route.WINDOW, Surface.MAIN));
        assertFalse(ExportPresent.clearsBeforeFrame(RenderRoute.Route.OWN, Surface.MAIN));
        assertFalse(ExportPresent.clearsBeforeFrame(RenderRoute.Route.OWN, Surface.WINDOW));
        assertFalse(ExportPresent.clearsBeforeFrame(RenderRoute.Route.WINDOW, Surface.WINDOW));
    }
}
