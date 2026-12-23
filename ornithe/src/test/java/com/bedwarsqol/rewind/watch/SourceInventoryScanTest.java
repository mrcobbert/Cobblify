package com.bedwarsqol.rewind.watch;

import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.bedwarsqol.rewind.watch.PlaybackIsolationScanTest.javaFiles;
import static com.bedwarsqol.rewind.watch.PlaybackIsolationScanTest.mainRoot;
import static com.bedwarsqol.rewind.watch.PlaybackIsolationScanTest.read;
import static com.bedwarsqol.rewind.watch.PlaybackIsolationScanTest.rel;
import static com.bedwarsqol.rewind.watch.PlaybackIsolationScanTest.strip;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

/**
 * Over every main source file, not only the feature packages: which classes start a program, that none listens on a
 * port, and that the Spotify module keeps to its own (TASK 2026-12-23 A11, A12, A20). A new site fails here until a
 * reviewer adds it with its reason.
 */
public class SourceInventoryScanTest {

    private static final Pattern PROGRAM = Pattern.compile(
            "\\bnew\\s+ProcessBuilder\\s*\\(|\\bgetRuntime\\s*\\(\\s*\\)\\s*\\.\\s*exec\\s*\\(|\\.\\s*exec\\s*\\(");
    private static final Pattern PORT = Pattern.compile("\\bServerSocket|\\bHttpServer\\b|\\bDatagramSocket\\b"
            + "|\\bServerBootstrap\\b|\\bNioServerSocketChannel\\b|\\bMulticastSocket\\b");

    private static final Map<String, String> PROGRAMS = new TreeMap<String, String>();

    static {
        PROGRAMS.put("rewind/export/HelperProcess.java", "Rewind Export's encoder, from an argument list");
        PROGRAMS.put("rewind/RewindDir.java", "shows a file in Finder or Explorer");
        PROGRAMS.put("spotify/SpotifyHelper.java", "cobblify-media, from an argument list with a minimal environment, "
                + "its digest checked before every start (SpotifyHelperFiles)");
    }

    /** Every main source by its path under {@code com/bedwarsqol}, comments and strings stripped. */
    private static Map<String, String> sources(boolean strip) throws IOException {
        Map<String, String> out = new TreeMap<String, String>();
        for (File root : new File[]{mainRoot(), QueuedWorkScanTest.commonRoot()}) {
            File base = new File(root, "com/bedwarsqol");
            for (File f : javaFiles(base)) {
                out.put(rel(base, f), strip ? strip(read(f)) : read(f));
            }
        }
        return out;
    }

    private static Set<String> using(Pattern p) throws IOException {
        Set<String> out = new TreeSet<String>();
        for (Map.Entry<String, String> e : sources(true).entrySet()) {
            Matcher m = p.matcher(e.getValue());
            if (m.find()) {
                out.add(e.getKey());
            }
        }
        return out;
    }

    @Test
    public void onlyReviewedClassesStartPrograms() throws IOException {
        assertEquals(PROGRAMS.keySet(), using(PROGRAM));
    }

    @Test
    public void nothingListensOnAPort() throws IOException {
        assertEquals(new TreeSet<String>(), using(PORT));
    }

    /** TASK A20: no command, chat line, packet or chat click event reaches the module; the card's own click is the one way in. */
    @Test
    public void onlyListedClassesReachTheSpotifyModule() throws IOException {
        Pattern reach = Pattern.compile("\\bSpotify\\s*\\.\\s*(get|KEYS)\\b|\\bSpotify(Controls|Helper|HelperFiles|Protocol|Ask)\\b"
                + "|\\bimport\\s+(static\\s+)?com\\.bedwarsqol\\.spotify\\.(\\*|Spotify\\.)");
        Set<String> outside = new TreeSet<String>();
        for (String f : using(reach)) {
            if (!f.startsWith("spotify/")) outside.add(f);
        }
        assertEquals(new TreeSet<String>(java.util.Arrays.asList(
                "BedwarsQol.java", // the client tick and the four keys
                "hud/LiveHudSource.java", // reads the song
                "hud/SpotifyHud.java", // draws the card
                "mixin/GuiChatMixin.java")), outside); // a left click on the card while the chat is open
    }

    @Test
    public void theSpotifyModuleKeepsToItself() throws IOException {
        Pattern login = Pattern.compile("(?i)oauth|client_?secret|access_?token|api\\.spotify\\.com|accounts\\.spotify\\.com");
        Pattern log = Pattern.compile("\\bLOGGER\\b|\\bLogger\\b|System\\s*\\.\\s*(out|err)|printStackTrace");
        int seen = 0;
        for (Map.Entry<String, String> e : sources(false).entrySet()) {
            assertFalse(e.getKey() + " has a Spotify login", login.matcher(e.getValue()).find()
                    && e.getValue().contains("potify"));
            if (e.getKey().startsWith("spotify/")) {
                seen++;
                assertFalse(e.getKey() + " writes to a log", log.matcher(strip(e.getValue())).find());
            }
        }
        assertFalse(seen == 0);
    }
}
