package com.bedwarsqol.spotify;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The running {@code cobblify-media} program (PLAN "The game side"; TASK A12, A14, A15). It is started from an argument
 * list, never a shell, with a minimal environment, and spoken to over its own input and output only. Nothing it does
 * can throw into the game: lines are at most {@value #LINE} bytes, what is not understood is dropped, a helper that has
 * been silent for 15 seconds is killed, and one that stopped is started again by {@link RestartRule}.
 *
 * <p>Closing its input ends it, and it then puts quiet back by itself; that also happens when the game dies. Methods
 * are for the client thread. Nothing here writes a song's text anywhere.
 */
public final class SpotifyHelper {

    /** The checked program, or null when there is none to run ({@link SpotifyHelperFiles}). */
    public interface Program {
        List<String> command() throws IOException;
    }

    /** Starts the program. */
    public interface Launcher {
        Process start(List<String> command) throws IOException;
    }

    private enum Kind { NORMAL, ASK, RESTORE }

    static final int LINE = 4096;
    private static final long SILENCE = 15_000_000_000L;
    /** A longer gap between two ticks: the computer slept, or a recording played. */
    private static final long STOOD_STILL = 5_000_000_000L;
    private static final long END_MS = 2_000;
    private static final int COMMANDS = 32;
    private static final String STOP = "";

    private static final String[] WINDOWS_ENVIRONMENT = {
        "SystemRoot", "SystemDrive", "windir", "TEMP", "TMP", "USERPROFILE", "LOCALAPPDATA", "APPDATA"};
    private static final String[] MAC_ENVIRONMENT = {"HOME", "TMPDIR", "USER", "__CF_USER_TEXT_ENCODING"};

    private final Program program;
    private final Launcher launcher;
    private final RestartRule restarts = new RestartRule();
    private boolean wanted;
    private long startAt;
    private long tickedAt;
    private Run run;

    public SpotifyHelper(Program program, Launcher launcher) {
        this.program = program;
        this.launcher = launcher;
    }

    /** In the game: its own folder, and only the variables the system's libraries need. */
    public static Launcher inFolder(final File folder, final boolean windows) {
        return command -> {
            ProcessBuilder b = new ProcessBuilder(command).directory(folder);
            Map<String, String> env = b.environment();
            Map<String, String> few = environment(env, windows);
            env.clear();
            env.putAll(few);
            return b.start();
        };
    }

    static Map<String, String> environment(Map<String, String> all, boolean windows) {
        Map<String, String> out = new HashMap<String, String>();
        for (String name : windows ? WINDOWS_ENVIRONMENT : MAC_ENVIRONMENT) {
            for (Map.Entry<String, String> e : all.entrySet()) {
                // Windows does not care how a name is written, but the map does.
                if (windows ? e.getKey().equalsIgnoreCase(name) : e.getKey().equals(name)) {
                    out.put(name, e.getValue());
                }
            }
        }
        return out;
    }

    /** Starts it, or starts it anew. {@code ask}: on macOS it may put the system's question on screen, once. */
    public void start(boolean ask, long now) {
        end();
        wanted = true;
        startAt = now;
        tickedAt = now;
        run = new Run(ask ? Kind.ASK : Kind.NORMAL, now);
    }

    /** Only puts back what a killed helper left of quiet, then goes by itself. */
    public void restore(long now) {
        if (run == null) {
            run = new Run(Kind.RESTORE, now);
        }
    }

    public void stop() {
        wanted = false;
        end();
    }

    private void end() {
        if (run != null) {
            run.stop();
            run = null;
        }
    }

    /** Every client tick: starts it again after a crash, and ends one that hangs. */
    public void tick(long now) {
        if (run != null && now - tickedAt > STOOD_STILL) {
            run.heard = now; // the helper slept too: that is not its silence
        }
        tickedAt = now;
        if (run != null && run.ended) {
            boolean restore = run.kind == Kind.RESTORE;
            long wait = restore || run.useless ? -1 : restarts.afterCrash();
            run = null;
            if (wait < 0) {
                wanted = false;
            }
            startAt = now + wait;
        }
        if (run != null && run.kind != Kind.RESTORE && now - run.heard > SILENCE) {
            run.kill();
        }
        if (wanted && run == null && now - startAt >= 0) {
            run = new Run(Kind.NORMAL, now);
        }
    }

    /** It runs, or will again. */
    public boolean active() {
        return wanted;
    }

    public SongState song() {
        return run == null ? SongState.NOTHING : run.song;
    }

    /** A cover that came since the last call (Windows), else null. */
    public int[] takeCover() {
        return run == null ? null : run.cover.getAndSet(null);
    }

    /** One of the protocol's commands. Dropped when nothing runs or the helper does not read. */
    public void send(String command) {
        if (run != null) {
            run.commands.offer(command);
        }
    }

    /** One life of the program. */
    private final class Run {
        final Kind kind;
        final BlockingQueue<String> commands = new ArrayBlockingQueue<String>(COMMANDS);
        final AtomicReference<int[]> cover = new AtomicReference<int[]>();
        volatile SongState song = SongState.NOTHING;
        /** When the last line that means something came. */
        volatile long heard;
        /** No program, or one of another version: starting it again would not help. */
        volatile boolean useless;
        volatile boolean ended;
        private boolean stopped;
        private Process process;

        Run(Kind kind, long now) {
            this.kind = kind;
            this.heard = now;
            thread("cobblify-spotify", this::live);
        }

        private void live() {
            try {
                List<String> command = program.command();
                if (command == null) {
                    useless = true;
                    return;
                }
                command = new ArrayList<String>(command);
                if (kind == Kind.ASK) {
                    command.add("--ask");
                } else if (kind == Kind.RESTORE) {
                    command.add("--restore");
                }
                final Process p;
                synchronized (this) {
                    if (stopped) {
                        return;
                    }
                    p = process = launcher.start(command);
                }
                thread("cobblify-spotify-errors", () -> drain(p.getErrorStream()));
                thread("cobblify-spotify-writer", () -> write(p.getOutputStream()));
                read(p.getInputStream());
            } catch (IOException | RuntimeException e) {
                // counted as a crash
            } finally {
                song = SongState.NOTHING;
                ended = true;
                commands.clear();
                commands.offer(STOP);
                Process p = process;
                if (p != null) {
                    reap(p);
                }
            }
        }

        void stop() {
            final Process p;
            synchronized (this) {
                stopped = true;
                p = process;
            }
            commands.clear();
            commands.offer(STOP);
            if (p != null) {
                thread("cobblify-spotify-end", () -> reap(p));
            }
        }

        synchronized void kill() {
            if (process != null) {
                process.destroyForcibly();
            }
        }

        private void write(OutputStream to) {
            try (OutputStream out = to) {
                for (String c = commands.take(); !c.equals(STOP); c = commands.take()) {
                    out.write((c + "\n").getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                }
            } catch (IOException e) {
                // it is gone; the reader sees that too
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        private void read(InputStream in) throws IOException {
            byte[] chunk = new byte[8192];
            byte[] line = new byte[LINE];
            int length = 0;
            SpotifyProtocol.CoverParts parts = new SpotifyProtocol.CoverParts();
            boolean ready = false;
            for (int n; (n = in.read(chunk)) >= 0; ) {
                for (int i = 0; i < n; i++) {
                    if (chunk[i] != '\n') {
                        if (length < LINE) {
                            line[length] = chunk[i];
                        }
                        length = Math.min(length + 1, LINE + 1); // one more than fits: too long
                        continue;
                    }
                    SpotifyProtocol.Line l = length > LINE ? null : SpotifyProtocol.parse(
                            new String(line, 0, length, StandardCharsets.UTF_8), System.nanoTime());
                    length = 0;
                    if (l == null || !ready && l.ready < 0) {
                        continue;
                    }
                    if (l.ready >= 0 && l.ready != SpotifyProtocol.PROTOCOL) {
                        useless = true;
                        return;
                    }
                    ready = true;
                    heard = System.nanoTime();
                    if (l.song != null) {
                        song = l.song;
                    } else if (l.part != null) {
                        int[] whole = parts.add(l.part);
                        if (whole != null) {
                            cover.set(whole);
                        }
                    }
                }
            }
        }
    }

    /** Its input is closed: it goes by itself, or it is killed. */
    private static void reap(Process p) {
        try {
            if (!p.waitFor(END_MS, TimeUnit.MILLISECONDS)) {
                p.destroyForcibly();
            }
        } catch (InterruptedException e) {
            p.destroyForcibly();
            Thread.currentThread().interrupt();
        }
    }

    private static void drain(InputStream in) {
        byte[] b = new byte[4096];
        try {
            while (in.read(b) >= 0) {
                // nothing of it is kept
            }
        } catch (IOException e) {
            // closed
        }
    }

    private static void thread(String name, Runnable r) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        t.start();
    }
}
