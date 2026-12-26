package com.bedwarsqol.rewind.watch;

import com.bedwarsqol.rewind.RewindFormat;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Every extension tag this build writes says when playback applies it. A tag left out of {@link ExtRecords#scope}
 * gets {@code NONE} and is never handed to a part, with no error anywhere.
 */
public class ExtRecordsScopeTest {

    @Test
    public void everyWrittenTagHasAScope() {
        for (int tag : RewindFormat.EXT_TAGS) {
            ExtRecords.Scope s = ExtRecords.scope(tag);
            if (tag == RewindFormat.TAG_TICK_HEAD) {
                assertEquals("TICK_HEAD builds the tick table, no part gets it", ExtRecords.Scope.NONE, s);
            } else {
                assertTrue("tag 0x" + Integer.toHexString(tag) + " (" + RewindFormat.extName(tag)
                        + ") has no scope in ExtRecords.scope", s == ExtRecords.Scope.TICK || s == ExtRecords.Scope.TIME);
            }
        }
    }

    @Test
    public void anUnknownTagIsNotHandedToParts() {
        assertEquals(ExtRecords.Scope.NONE, ExtRecords.scope(0xFE));
        assertEquals(null, RewindFormat.extName(0xFE));
    }
}
