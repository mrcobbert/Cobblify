package com.bedwarsqol.stats;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Duels as a {@link StatsGame}: its route and cache file, how a backend player object becomes {@link DuelsStats}
 * (the same envelope and state rules as Bed Wars, overall plus per-mode numbers, rank handling), and the disk form
 * (OK, never played and nicked survive a round trip; an error is never loaded; Urchin tags stay in memory).
 */
public class DuelsStatsGameTest {

    private static final DuelsStatsGame GAME = DuelsStatsGame.INSTANCE;

    private static JsonObject json(String s) {
        return new JsonParser().parse(s.replace('\'', '"')).getAsJsonObject();
    }

    private static final String OK_BODY = "{'success':true,'state':'OK','displayName':'RealName','rank':'mvp_plus',"
            + "'overall':{'wins':4844,'losses':1200,'kills':9000,'deaths':3000},"
            + "'modes':{'uhc':{'wins':2616,'bestWinstreak':31},'classic':{'wins':120,'bestWinstreak':0},"
            + "'sumo':{'wins':0,'bestWinstreak':5},'bridge':{'wins':1000,'bestWinstreak':12},"
            + "'megaWalls':{'wins':0,'bestWinstreak':0}}}";

    /** Every field a surface can read, in one line. */
    static String describe(DuelsStats s) {
        if (s == null) return "null";
        StringBuilder sb = new StringBuilder();
        sb.append(s.state()).append(" name=").append(s.displayName())
                .append(" rank=").append(s.rankPrefix()).append(" code=").append(s.rankCode())
                .append(" prov=").append(s.rankProvenance())
                .append(" W/L/K/D=").append(s.wins).append('/').append(s.losses).append('/')
                .append(s.kills).append('/').append(s.deaths)
                .append(" modes=");
        if (!s.hasModeNumbers()) {
            sb.append("none");
        } else {
            List<String> m = new ArrayList<String>();
            for (Map.Entry<DuelsMode, DuelsStats.ModeStats> e : s.modes().entrySet()) {
                m.add(e.getKey().jsonKey() + ":" + e.getValue().wins + "/" + e.getValue().bestWinstreak);
            }
            sb.append(m);
        }
        sb.append(" tags=").append(s.urchinTags().size());
        return sb.toString();
    }

    @Test
    public void routeIdAndCacheFile() {
        assertEquals("duels", GAME.id());
        assertEquals("duels", GAME.route());
        assertEquals("cobblify-duels-cache-v1.json", GAME.cacheFileName());
    }

    @Test
    public void okBodyParsesOverallModesAndRank() {
        DuelsStats s = GAME.parse(json(OK_BODY), "asked");
        assertEquals("OK name=RealName rank=§b[MVP§c+§b] code=mvp_plus prov=NON_ELEVATED W/L/K/D=4844/1200/9000/3000"
                + " modes=[uhc:2616/31, sumo:0/5, megaWalls:0/0, bridge:1000/12, classic:120/0] tags=0", describe(s));
        assertEquals(2616, s.mode(DuelsMode.UHC).wins);
        assertNull("a mode the body did not carry has no number", s.mode(DuelsMode.SKYWARS));
        assertNull(s.mode(DuelsMode.OVERALL));
        assertEquals(4844.0 / 1200.0, s.wlr, 1e-9);
        assertEquals(3.0, s.kdr, 1e-9);
    }

    @Test
    public void ratiosWithAZeroDenominatorAreTheNumerator() {
        DuelsStats s = GAME.parse(json("{'state':'OK','displayName':'X','overall':"
                + "{'wins':30,'losses':0,'kills':50,'deaths':0}}"), "X");
        assertEquals(30.0, s.wlr, 1e-9);
        assertEquals(50.0, s.kdr, 1e-9);
    }

    @Test
    public void requestedNameStandsInForAMissingDisplayName() {
        DuelsStats s = GAME.parse(json("{'success':true,'state':'OK','overall':{'wins':1}}"), "Asked");
        assertEquals("Asked", s.displayName());
        DuelsStats empty = GAME.parse(json("{'success':true,'state':'OK','displayName':'','overall':{}}"), "Asked");
        assertEquals("Asked", empty.displayName());
    }

    @Test
    public void rankFollowsBedWarsRules() {
        DuelsStats rankless = GAME.parse(json("{'state':'OK','displayName':'A','overall':{}}"), "A");
        assertEquals("", rankless.rankPrefix());
        assertEquals("a fetched rankless account is known rankless", "", rankless.rankCode());
        assertSame(RankProvenance.NON_ELEVATED, rankless.rankProvenance());

        DuelsStats superstar = GAME.parse(json("{'state':'OK','displayName':'A','rank':'superstar','overall':{}}"),
                "A");
        assertEquals("§6[MVP§c++§6]", superstar.rankPrefix());
        assertSame(RankProvenance.ELEVATED, superstar.rankProvenance());

        DuelsStats unknownCode = GAME.parse(json("{'state':'OK','displayName':'A','rank':'wizard','overall':{}}"),
                "A");
        assertEquals("", unknownCode.rankPrefix());
        assertEquals("wizard", unknownCode.rankCode());
        assertSame(RankProvenance.NON_ELEVATED, unknownCode.rankProvenance());

        for (DuelsStats s : new DuelsStats[]{GAME.nicked(), GAME.error(), DuelsStats.neverPlayed("A")}) {
            assertSame(RankProvenance.UNKNOWN, s.rankProvenance());
            assertEquals("", s.rankPrefix());
            assertNull(s.rankCode());
        }
    }

    @Test
    public void missingModesOrAModesErrorKeepOverallOnly() {
        DuelsStats noModes = GAME.parse(json("{'state':'OK','displayName':'A','overall':"
                + "{'wins':10,'losses':5,'kills':20,'deaths':10}}"), "A");
        assertEquals("OK name=A rank= code= prov=NON_ELEVATED W/L/K/D=10/5/20/10 modes=none tags=0",
                describe(noModes));

        DuelsStats modesError = GAME.parse(json("{'state':'OK','displayName':'A','modesError':'parse_failed',"
                + "'overall':{'wins':10,'losses':5,'kills':20,'deaths':10},"
                + "'modes':{'uhc':{'wins':3,'bestWinstreak':1}}}"), "A");
        assertEquals("OK name=A rank= code= prov=NON_ELEVATED W/L/K/D=10/5/20/10 modes=none tags=0",
                describe(modesError));

        DuelsStats emptyModes = GAME.parse(json("{'state':'OK','displayName':'A','overall':{'wins':10},"
                + "'modes':{}}"), "A");
        assertFalse(emptyModes.hasModeNumbers());

        DuelsStats junkMode = GAME.parse(json("{'state':'OK','displayName':'A','overall':{'wins':10},"
                + "'modes':{'uhc':7,'unknownMode':{'wins':9}}}"), "A");
        assertFalse("a mode that is not an object, or a key the page does not list, is ignored",
                junkMode.hasModeNumbers());
    }

    @Test
    public void flatTopLevelFieldsStandInForAMissingOverallObject() {
        DuelsStats s = GAME.parse(json("{'state':'OK','displayName':'A','wins':7,'losses':2,'kills':3,'deaths':1}"),
                "A");
        assertEquals("OK name=A rank= code= prov=NON_ELEVATED W/L/K/D=7/2/3/1 modes=none tags=0", describe(s));
    }

    @Test
    public void statesFollowBedWarsRules() {
        assertEquals("NEVER_PLAYED name=Fresh rank= code=null prov=UNKNOWN W/L/K/D=0/0/0/0 modes=none tags=0",
                describe(GAME.parse(json("{'success':true,'state':'NEVER_PLAYED','displayName':'Fresh'}"), "x")));
        assertEquals("NEVER_PLAYED name=asked rank= code=null prov=UNKNOWN W/L/K/D=0/0/0/0 modes=none tags=0",
                describe(GAME.parse(json("{'success':true,'state':'NEVER_PLAYED'}"), "asked")));
        assertSame(StatsState.NICKED, GAME.parse(json("{'success':true,'state':'NICKED'}"), "x").state());
        assertSame(StatsState.NICKED, GAME.parse(json("{'success':false,'state':'NICKED'}"), "x").state());
        assertSame(StatsState.ERROR, GAME.parse(json("{'success':false,'state':'ERROR'}"), "x").state());
        assertSame(StatsState.ERROR, GAME.parse(json("{'success':false}"), "x").state());
        assertSame(StatsState.ERROR, GAME.parse(json("{'success':true,'state':'SOMETHING_NEW'}"), "x").state());
        assertNull(GAME.nicked().displayName());
        assertNull(GAME.error().displayName());
        assertSame(StatsState.NICKED, GAME.nicked().state());
        assertSame(StatsState.ERROR, GAME.error().state());
    }

    @Test
    public void okNeverPlayedAndNickedSurviveTheDiskRoundTrip() {
        List<DuelsStats> cases = Arrays.asList(
                GAME.parse(json(OK_BODY), "asked"),
                GAME.parse(json("{'state':'OK','displayName':'A','overall':{'wins':10,'losses':5}}"), "A"),
                GAME.parse(json("{'state':'OK','displayName':'B','rank':'superstar','overall':{'wins':1},"
                        + "'modes':{}}"), "B"),
                DuelsStats.neverPlayed("Fresh"),
                GAME.nicked());
        for (DuelsStats s : cases) {
            assertEquals(describe(s), describe(GAME.fromDisk(GAME.toDisk(s))));
        }
    }

    @Test
    public void diskFormFieldsAndNoUrchinTags() {
        DuelsStats tagged = GAME.parse(json(OK_BODY), "asked").withUrchinTags(
                Collections.singletonList(new UrchinTag("sniper", "r", 1L, null)));
        JsonObject disk = GAME.toDisk(tagged);
        List<String> fields = new ArrayList<String>();
        for (Map.Entry<String, ?> e : disk.entrySet()) fields.add(e.getKey());
        assertEquals(Arrays.asList("state", "displayName", "rankPrefix", "rankCode", "wins", "losses", "kills",
                "deaths", "modes"), fields);
        assertEquals(0, GAME.fromDisk(disk).urchinTags().size());
    }

    @Test
    public void anErrorOrAnUnreadableEntryIsNeverLoaded() {
        assertNull(GAME.fromDisk(GAME.toDisk(GAME.error())));
        assertNull(GAME.fromDisk(json("{}")));
        assertNull(GAME.fromDisk(json("{'state':'SOMETHING_NEW'}")));
    }

    @Test
    public void urchinTagsAreCarriedOnACopyOfTheSameType() {
        DuelsStats base = GAME.parse(json(OK_BODY), "asked");
        UrchinTag sniper = new UrchinTag("sniper", "r", 1L, null);
        UrchinTag caution = new UrchinTag("caution", "r", 1L, null);
        UrchinTag expired = new UrchinTag("confirmed_cheater", "r", 1L, 5L);
        PlayerStats tagged = base.withUrchinTags(Arrays.asList(caution, sniper, expired));
        assertTrue(tagged instanceof DuelsStats);
        assertEquals(describe(base).replace("tags=0", "tags=3"), describe((DuelsStats) tagged));
        assertSame(sniper, tagged.priorityUrchinTag(10L));
        assertEquals(0, base.urchinTags().size());
        assertNull(base.priorityUrchinTag(10L));
    }
}
