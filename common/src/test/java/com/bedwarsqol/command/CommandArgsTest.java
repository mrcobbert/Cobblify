package com.bedwarsqol.command;

import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

/**
 * Pins the empty-token drop (F11). A typed command line is split on a single space, so
 * {@code /cobblify mode  solo} reaches the handler as {@code ["mode", "", "solo"]} and the mode read
 * {@code args[1]} as the empty token ("Unknown mode ''"). This runs before dispatch; a line split on
 * {@code \s+} has nothing for it to do.
 */
public class CommandArgsTest {

    @Test
    public void doubledSpaceInsideTheLineIsDropped() {
        assertArrayEquals(new String[]{"mode", "solo"}, CommandArgs.dropEmpty("mode  solo".split(" ")));
    }

    @Test
    public void leadingSpacesAreDropped() {
        assertArrayEquals(new String[]{"Steve"}, CommandArgs.dropEmpty("  Steve".split(" ")));
    }

    @Test
    public void emptyStaysEmpty() {
        assertEquals(0, CommandArgs.dropEmpty(new String[0]).length);
    }

    @Test
    public void nullIsEmpty() {
        assertEquals(0, CommandArgs.dropEmpty(null).length);
    }

    @Test
    public void aCleanLineIsUnchanged() {
        assertArrayEquals(new String[]{"mode", "solo"},
                CommandArgs.dropEmpty(new String[]{"mode", "solo"}));
    }
}
