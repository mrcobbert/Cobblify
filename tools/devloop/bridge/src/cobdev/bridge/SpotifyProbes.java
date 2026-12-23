package cobdev.bridge;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * A made-up Spotify for the Spotify card: {@code spotify-song} puts a stand-in for the helper program behind the real
 * module (its protocol, its reader and writer, its commands), so the card can be looked at and clicked without Spotify
 * and without the helper. Cobblify is reached by reflection, as in {@link OverlayProbes}; there is no product hook.
 */
final class SpotifyProbes {

    static final String SPOTIFY = "com.bedwarsqol.spotify.Spotify";
    static final String HELPER = "com.bedwarsqol.spotify.SpotifyHelper";

    /** The stand-in in use, and the module's own helper to put back. */
    private static FakeProgram program;
    private static Object own;

    private SpotifyProbes() {
    }

    static Object run(String name, List<String> args) throws Exception {
        switch (name) {
            case "spotify-song":
                return song(args);
            case "spotify-sent":
                return sent();
            case "spotify-end":
                return Bridge.onMain(SpotifyProbes::end);
            default:
                throw new Refused("unknown probe " + name);
        }
    }

    /** {@code spotify-song playing|paused|none TITLE ARTIST [VOLUME [quiet]]}; a volume of -1 offers no level. */
    private static Object song(List<String> args) throws Exception {
        if (args.size() < 3 || args.size() > 5 || !Arrays.asList("playing", "paused", "none").contains(args.get(0))) {
            throw new Refused("probe spotify-song playing|paused|none TITLE ARTIST [VOLUME [quiet]]");
        }
        int volume;
        try {
            volume = args.size() > 3 ? Integer.parseInt(args.get(3)) : 60;
        } catch (NumberFormatException e) {
            throw new Refused("VOLUME is -1 to 100");
        }
        if (volume < -1 || volume > 100) throw new Refused("VOLUME is -1 to 100");
        boolean quiet = args.size() > 4 && "quiet".equals(args.get(4));
        return Bridge.onMain(() -> {
            if (program == null || !program.isAlive()) install();
            program.show(args.get(0), args.get(1), args.get(2), volume, quiet);
            return Bridge.ok();
        });
    }

    private static Object sent() {
        Map<String, Object> out = Bridge.ok();
        out.put("sent", program == null ? new ArrayList<String>() : program.takeSent());
        return out;
    }

    private static void install() throws Exception {
        Object spotify = Class.forName(SPOTIFY).getMethod("get").invoke(null);
        Field field = helperField();
        if (own == null) own = field.get(spotify);
        HELPER_CLASS().getMethod("stop").invoke(field.get(spotify));
        FakeProgram fake = new FakeProgram();
        Class<?> programType = Class.forName(HELPER + "$Program"), launcherType = Class.forName(HELPER + "$Launcher");
        Object command = Proxy.newProxyInstance(programType.getClassLoader(), new Class<?>[]{programType},
                (proxy, method, a) -> new ArrayList<>(Arrays.asList("stand-in")));
        Object launcher = Proxy.newProxyInstance(launcherType.getClassLoader(), new Class<?>[]{launcherType},
                (proxy, method, a) -> fake);
        Object helper = HELPER_CLASS().getConstructor(programType, launcherType).newInstance(command, launcher);
        HELPER_CLASS().getMethod("start", boolean.class, long.class).invoke(helper, false, System.nanoTime());
        field.set(spotify, helper);
        program = fake;
    }

    private static Object end() throws Exception {
        if (own != null) {
            Object spotify = Class.forName(SPOTIFY).getMethod("get").invoke(null);
            HELPER_CLASS().getMethod("stop").invoke(helperField().get(spotify));
            helperField().set(spotify, own);
        }
        own = null;
        program = null;
        return Bridge.ok();
    }

    private static Class<?> HELPER_CLASS() throws ClassNotFoundException {
        return Class.forName(HELPER);
    }

    private static Field helperField() throws Exception {
        Field f = Class.forName(SPOTIFY).getDeclaredField("helper");
        f.setAccessible(true);
        return f;
    }

    /** The helper's side of the protocol, in this process: answers its commands as Spotify would. */
    static final class FakeProgram extends Process {
        private final BlockingQueue<byte[]> lines = new LinkedBlockingQueue<>();
        private final List<String> sent = new ArrayList<>();
        private volatile boolean over;
        private String state = "none", title = "", artist = "";
        private int volume, loud, covers;
        private boolean quiet;

        FakeProgram() {
            say("{\"ready\":true,\"protocol\":1}");
            Thread beat = new Thread(() -> {
                while (!over) {
                    say("{\"alive\":true}");
                    try {
                        Thread.sleep(2000);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            }, "cobdev-spotify");
            beat.setDaemon(true);
            beat.start();
        }

        synchronized void show(String state, String title, String artist, int volume, boolean quiet) {
            boolean other = !title.equals(this.title) || !artist.equals(this.artist);
            this.state = state;
            this.title = title;
            this.artist = artist;
            this.volume = volume;
            this.loud = quiet ? Math.min(100, volume * 5) : volume;
            this.quiet = quiet;
            song();
            if (other && !"none".equals(state)) cover(title.hashCode());
        }

        synchronized List<String> takeSent() {
            List<String> out = new ArrayList<>(sent);
            sent.clear();
            return out;
        }

        private void song() {
            boolean any = !"none".equals(state);
            say("{\"state\":" + quoted(state) + ",\"title\":" + quoted(title) + ",\"artist\":" + quoted(artist)
                    + ",\"position\":70000,\"duration\":200000,\"volume\":" + (any ? volume : -1) + ",\"quiet\":" + quiet
                    + ",\"previous\":" + any + ",\"toggle\":" + any + ",\"next\":" + any
                    + ",\"permission\":\"none-needed\",\"art\":\"\"}");
        }

        /** A made-up picture: two colours of the song's own, with a frame, so its edges and its middle can be checked. */
        private void cover(int seed) {
            covers++;
            for (int part = 0; part < 32; part++) {
                byte[] rgb = new byte[4 * 128 * 3];
                for (int i = 0; i < 4 * 128; i++) {
                    int x = i % 128, y = part * 4 + i / 128;
                    int c = x < 6 || y < 6 || x > 121 || y > 121 ? 0xE03C31 : (x + y) / 32 % 2 == 0 ? seed | 0x404040 : ~seed & 0x7F7F7F;
                    rgb[3 * i] = (byte) (c >> 16);
                    rgb[3 * i + 1] = (byte) (c >> 8);
                    rgb[3 * i + 2] = (byte) c;
                }
                say("{\"cover\":" + covers + ",\"part\":" + part + ",\"rgb\":\"" + Base64.getEncoder().encodeToString(rgb) + "\"}");
            }
        }

        private synchronized void command(String line) {
            sent.add(line);
            if (line.equals("toggle")) {
                state = "playing".equals(state) ? "paused" : "playing";
            } else if (line.equals("quiet on") && !quiet) {
                quiet = true;
                loud = volume;
                volume = Math.max(1, volume / 5);
            } else if (line.equals("quiet off") && quiet) {
                quiet = false;
                volume = loud;
            } else if (line.startsWith("volume ")) {
                quiet = false;
                volume = loud = Integer.parseInt(line.substring(7));
            }
            song();
        }

        private static String quoted(String s) {
            return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
        }

        private void say(String line) {
            lines.add((line + "\n").getBytes(StandardCharsets.UTF_8));
        }

        @Override
        public OutputStream getOutputStream() {
            return new OutputStream() {
                private final ByteArrayOutputStream line = new ByteArrayOutputStream();

                @Override
                public void write(int b) {
                    if (b != '\n') {
                        line.write(b);
                        return;
                    }
                    command(new String(line.toByteArray(), StandardCharsets.US_ASCII));
                    line.reset();
                }

                @Override
                public void close() {
                    destroy();
                }
            };
        }

        @Override
        public InputStream getInputStream() {
            return new InputStream() {
                private byte[] now = new byte[0];
                private int at;

                @Override
                public int read() throws IOException {
                    byte[] one = new byte[1];
                    return read(one, 0, 1) < 0 ? -1 : one[0] & 255;
                }

                @Override
                public int read(byte[] to, int from, int length) throws IOException {
                    while (at == now.length) {
                        try {
                            now = lines.take();
                        } catch (InterruptedException e) {
                            throw new IOException(e);
                        }
                        at = 0;
                        if (now.length == 0) {
                            lines.add(now);
                            return -1;
                        }
                    }
                    int n = Math.min(length, now.length - at);
                    System.arraycopy(now, at, to, from, n);
                    at += n;
                    return n;
                }
            };
        }

        @Override
        public InputStream getErrorStream() {
            return new ByteArrayInputStream(new byte[0]);
        }

        @Override
        public int waitFor() throws InterruptedException {
            while (!over) Thread.sleep(20);
            return 0;
        }

        @Override
        public int exitValue() {
            if (!over) throw new IllegalThreadStateException();
            return 0;
        }

        @Override
        public boolean isAlive() {
            return !over;
        }

        @Override
        public void destroy() {
            over = true;
            lines.add(new byte[0]);
        }
    }
}
