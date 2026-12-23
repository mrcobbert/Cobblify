package com.bedwarsqol.gui.sheet;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class SheetFormatTest {

    @Test
    public void valuesPrintLikeToFixed() {
        SheetSchema.Row x = SheetSchema.row("handX");
        assertEquals("-0.30", SheetFormat.number(x, -0.3));
        assertEquals("0.00", SheetFormat.number(x, -0.0));
        assertEquals("0.00", SheetFormat.number(x, -0.001));
        assertEquals("5s", SheetFormat.number(SheetSchema.row("stackWindow"), 5));
    }

    /** Games Kept: 10 to 100 in tens, then a stop that reads Unlimited; a typed number past 100 lands on it. */
    @Test
    public void theLastStopCanBeAWord() {
        SheetSchema.Row kept = SheetSchema.row("rewindGamesKept");
        assertEquals("10", SheetFormat.number(kept, 10));
        assertEquals("100", SheetFormat.number(kept, 100));
        assertEquals("Unlimited", SheetFormat.number(kept, 110));
        assertEquals(10, SheetFormat.atFraction(kept, 0), 0);
        assertEquals(100, SheetFormat.atFraction(kept, 0.9), 0);
        assertEquals(110, SheetFormat.atFraction(kept, 1), 0);
        assertEquals(50, SheetFormat.snap(kept, 47), 0);
        assertEquals("a plain slider keeps its number at the end", "30s",
                SheetFormat.number(SheetSchema.row("stackWindow"), 30));
    }

    @Test
    public void slidersSnapToTheirStepAndRange() {
        SheetSchema.Row scale = SheetSchema.row("handScale");
        assertEquals(1.25, SheetFormat.snap(scale, 1.2501), 0);
        assertEquals(2.0, SheetFormat.snap(scale, 9), 0);
        assertEquals(0.5, SheetFormat.atFraction(scale, -1), 0);
        SheetSchema.Row window = SheetSchema.row("stackWindow");
        assertEquals(16.0, SheetFormat.atFraction(window, 0.52), 0);
    }
}
