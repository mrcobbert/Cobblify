package com.bedwarsqol.spotify;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileWriter;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** A child process that behaves as {@code cobblify-media} does, or badly. Arguments: mode, a log file, the mod's own. */
public final class FakeSpotifyHelper {

    static final String TITLE = "Marker title 7391";

    /** The Mac before the player answered: the song from Spotify's broadcast, and nothing to control. */
    static final String UNDECIDED = "{\"state\":\"playing\",\"title\":\"" + TITLE + "\",\"artist\":\"Marker artist\","
            + "\"position\":1000,\"duration\":60000,\"volume\":-1,\"quiet\":false,\"previous\":false,\"toggle\":false,"
            + "\"next\":false,\"permission\":\"undecided\",\"art\":\"\"}";

    /** The same, with a song that played before the helper listened: it knows of none. */
    static final String BLOCKED = UNDECIDED.replace("playing", "none").replace(TITLE, "").replace("Marker artist", "")
            .replace("1000", "0").replace("60000", "0");

    private FakeSpotifyHelper() {}

    static String song(String state, int volume, boolean quiet) {
        return "{\"state\":\"" + state + "\",\"title\":\"" + TITLE + "\",\"artist\":\"Marker artist\",\"position\":1000,"
                + "\"duration\":60000,\"volume\":" + volume + ",\"quiet\":" + quiet + ",\"previous\":true,\"toggle\":true,"
                + "\"next\":true,\"permission\":\"none-needed\",\"art\":\"\"}";
    }

    private static void say(String line) {
        byte[] b = (line + "\n").getBytes(StandardCharsets.UTF_8);
        System.out.write(b, 0, b.length);
        System.out.flush();
    }

    public static void main(String[] args) throws Exception {
        String mode = args[0];
        File log = new File(args[1]);
        note(log, "start " + Arrays.asList(args).subList(2, args.length));
        if (mode.equals("silent")) {
            Thread.sleep(60_000);
        }
        if (mode.equals("crash")) {
            System.err.println(TITLE);
            System.exit(3);
        }
        say(mode.equals("other") ? "{\"ready\":true,\"protocol\":2}" : "{\"ready\":true,\"protocol\":1}");
        if (mode.equals("flood")) {
            byte[] junk = new byte[1 << 20];
            Arrays.fill(junk, (byte) '{');
            OutputStream out = System.out;
            for (int i = 0; i < 100; i++) {
                out.write(junk);
            }
            say("");
        }
        if (mode.equals("junk")) {
            say("not json");
            say("{\"state\":{\"a\":1}}");
            say("{\"state\":\"playing\"}");
            say("[]");
            say("\u0000\u00ff\ufffd");
        }
        boolean blocked = mode.equals("blocked");
        boolean undecided = blocked || mode.equals("undecided");
        say(blocked ? BLOCKED : undecided ? UNDECIDED : song("playing", 70, false));
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.US_ASCII));
        for (String line; (line = in.readLine()) != null; ) {
            note(log, line);
            if (undecided && line.equals("ask")) {
                say(song("playing", 70, false));
            }
            if (line.startsWith("quiet ")) {
                say(song("playing", line.endsWith("on") ? 14 : 70, line.endsWith("on")));
            }
        }
        if (mode.equals("stays")) {
            Thread.sleep(60_000);
        }
        note(log, "end");
    }

    private static void note(File log, String line) throws Exception {
        try (FileWriter w = new FileWriter(log, true)) {
            w.write(line + "\n");
        }
    }
}
