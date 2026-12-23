package com.bedwarsqol.rewind;

import com.bedwarsqol.config.ClientSettings;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;

/** The Games Kept setting reaches the store the writer prunes through, and a store never told keeps everything. */
public class GamesKeptWiringTest {

    @Rule
    public final TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void theSettingReachesTheStore() {
        RecordingStore store = new RecordingStore(tmp.getRoot());
        assertEquals(PruneRules.KEEP_ALL, store.keep());
        Rewind.keepGames(store, null, false);
        assertEquals("no settings yet", PruneRules.KEEP_ALL, store.keep());

        ClientSettings cfg = new ClientSettings();
        Rewind.keepGames(store, cfg, false);
        assertEquals(50, store.keep());
        cfg.rewindGamesKept = 20;
        Rewind.keepGames(store, cfg, true);
        assertEquals("lowered with the menu open: later", 50, store.keep());
        cfg.rewindGamesKept = 80;
        Rewind.keepGames(store, cfg, true);
        assertEquals("raised with the menu open: now", 80, store.keep());
        cfg.rewindGamesKept = 20;
        Rewind.keepGames(store, cfg, false);
        assertEquals(20, store.keep());
        cfg.rewindGamesKept = GamesKept.UNLIMITED;
        Rewind.keepGames(store, cfg, false);
        assertEquals(PruneRules.KEEP_ALL, store.keep());
    }
}
