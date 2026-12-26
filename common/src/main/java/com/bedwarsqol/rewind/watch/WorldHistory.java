package com.bedwarsqol.rewind.watch;

import com.bedwarsqol.rewind.ExtCodec;
import com.bedwarsqol.rewind.RecordingReader;
import com.bedwarsqol.rewind.RewindFormat;
import com.bedwarsqol.rewind.RewindFormat.Cursor;
import com.bedwarsqol.rewind.SelfTrackEncoder;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.IntPredicate;

/**
 * What still counts at a moment of a recording, so a jump back can put the world the client already has into an earlier
 * state instead of building a new one and playing from tick 0.
 *
 * <p>{@link #build} plays the whole recording once through a real {@link TickFeeder} (so order, ticks and
 * {@link PacketPolicy} are the feed's own) and gives every record a life: from the tick it was fed until a later record
 * replaces or ends it. Packets that carry several things (a tab list of 80 players, a metadata update) are split into
 * one packet per thing, so each thing has a life of its own. {@link #standing} then hands over, for a tick S and a
 * world that has run {@code now} ticks, ordinary protocol-47 packets: first what undoes the later world (remove its
 * entities, unload its chunks, put back changed blocks), then the records alive at S in recorded order. Vanilla's
 * handlers do the rest; this class knows no Minecraft type.
 *
 * <p><b>Time.</b> A record that runs down is handed over aged by the ticks since it was fed: world time, effect
 * durations, the title timer. An entity is spawned where its moves had brought it. Things that last less than
 * {@link #TAIL} ticks (particles, sounds, swings, fuses) are not kept: the real ticks after S bring them.
 *
 * <p><b>Only what is understood.</b> Every packet kind is named below. One that is not, or whose effect the client
 * works out by itself (pistons, falling blocks, a moving border), makes its world unusable from that tick on
 * ({@link #markFor} answers -1), and the seek is a full rebuild.
 *
 * <p>Built on one thread, read only afterwards.
 */
final class WorldHistory {

    /** Ticks between two marks. */
    static final int STEP = 40;
    /** Real ticks run after a mark, at least: longer than a fuse (80), the action bar (60), particles, a death (20). */
    static final int TAIL = 100;
    /** Ticks more than that, at most, to get to before a fireball was thrown (one flies for some seconds). */
    private static final int BEFORE_FLIGHT = 240;

    enum Kind { APPLY, BOUNDARY, HOOK, WINDOW, LOCAL }

    /** Takes the packets of {@link #standing}, in order. */
    interface Visitor {
        /**
         * @param fedAt    the tick the record was fed before (-1: a header)
         * @param position the record's {@link TickFeeder#recordIndex()}
         * @param buf      varint packet id and body; for {@link Kind#LOCAL} the extension tag, then its body
         */
        void record(Kind kind, long fedAt, long timeUs, long position, byte[] buf);
    }

    private static final long OPEN = Long.MAX_VALUE;
    private static final int CHAT_LINES = 100;
    private static final int CRACK_TICKS = 400;
    private static final int FRESH_VELOCITY = 20;
    private static final int MAX_DURATION = 32767;
    private static final int CONFUSION = 9;
    private static final int MAX_STRING = 1 << 20;
    /** In {@link Chunk#writes}: the block entity there changed, not the block. */
    private static final int TOUCH = 1 << 16;

    private enum Type { PLAIN, TIME, EFFECT, CRACK, MAP, PLACE, SPAWN, BED }

    /** One packet and its life: it counts at mark S when {@code fedAt < S <= end}. */
    private static final class Rec {
        final Kind kind;
        final long fedAt;
        final long timeUs;
        final long position;
        byte[] buf;
        int off;
        int len;
        long end = OPEN;
        Type type = Type.PLAIN;
        /** The map id, block position, or breaker of a typed record. */
        long group;
        /** Entities that were spawned with this tab entry: vanilla needs it to spawn them again. */
        int holds;
        boolean replaced;
        Rec follower;
        /** A map packet with icons only. */
        boolean icons;
        /** An effect that began with the longest duration: vanilla marks it as endless until it is taken away. */
        boolean endless;
        /** Whose spawn or bed this is. */
        Ent ent;

        Rec(Kind kind, long fedAt, long timeUs, long position, byte[] buf, int off, int len) {
            this.kind = kind;
            this.fedAt = fedAt;
            this.timeUs = timeUs;
            this.position = position;
            this.buf = buf;
            this.off = off;
            this.len = len;
        }

        boolean standsAt(long tick) {
            return fedAt < tick && tick <= end;
        }

        void keep() {
            if (off != 0 || len != buf.length) {
                buf = Arrays.copyOfRange(buf, off, off + len);
                off = 0;
            }
        }
    }

    /** One load of one chunk, until it is unloaded or loaded again. */
    private static final class Chunk {
        final int x;
        final int z;
        final long from;
        long end = OPEN;
        /** The load's data: in {@code header}, or in NET block {@code block} of the recording. */
        final byte[] header;
        final int block;
        final int off;
        final int len;
        final int mask;
        /** Block states while the history is built. */
        char[][] sections = new char[16][];
        /** Triples: tick, y z x (and {@link #TOUCH}), old state and new state. */
        int[] writes = new int[0];
        int count;

        Chunk(int x, int z, long from, byte[] header, int block, int off, int len, int mask) {
            this.x = x;
            this.z = z;
            this.from = from;
            this.header = header;
            this.block = block;
            this.off = off;
            this.len = len;
            this.mask = mask;
        }

        int get(int at) {
            char[] s = sections[at >> 12];
            return s == null ? 0 : s[at & 0xFFF];
        }

        void log(long tick, int at, int before, int after) {
            if (count + 3 > writes.length) {
                writes = Arrays.copyOf(writes, Math.max(12, writes.length * 2));
            }
            writes[count++] = (int) tick;
            writes[count++] = at;
            writes[count++] = before << 16 | after;
        }

        void set(long tick, int at, int state) {
            int before = get(at);
            if (before == state) {
                return;
            }
            char[] s = sections[at >> 12];
            if (s == null) {
                s = sections[at >> 12] = new char[4096];
            }
            s[at & 0xFFF] = (char) state;
            log(tick, at, before, state);
        }
    }

    /**
     * A recorded entity from its spawn to its removal. Its spawn packet is handed over with the place, turn and speed
     * it had at the mark: a teleport after the spawn would turn it over three ticks, and a move in them cuts that short.
     */
    private static final class Ent {
        private static final int POSE = 8;
        private static final int GROUND = 1 << 16;

        final int id;
        final long from;
        long end = OPEN;
        /** The spawn packet's id, and for an S0E its object type. */
        int packet;
        int type;
        boolean living;
        boolean self;
        Rec tab;
        final Map<Object, Rec> parts = new HashMap<Object, Rec>();
        int x;
        int y;
        int z;
        boolean ground;
        float yaw;
        float pitch;
        float toYaw;
        float toPitch;
        /** Ticks the turn still takes (living entities turn over three). */
        int turn;
        long turnFrom;
        boolean moved;
        /** In a bed or off what they rode, and not moved since. */
        boolean lay;
        int speedX;
        int speedY;
        int speedZ;
        long speedFrom;
        /** Per mark at which it changed: tick, x, y, z, turn and its aim, aim's pitch and ground, speed x y, speed z. */
        int[] poses = new int[0];
        int poseCount;

        Ent(int id, long from) {
            this.id = id;
            this.from = from;
        }

        void settle(long tick) {
            for (long n = tick - Math.max(0, turnFrom); turn > 0 && n > 0; n--, turn--) {
                yaw += wrap(toYaw - yaw) / turn;
                pitch += (toPitch - pitch) / turn;
            }
            turnFrom = tick;
        }

        void mark(long tick) {
            if (!moved) {
                return; // as it was spawned
            }
            settle(tick);
            boolean fresh = tick - speedFrom <= FRESH_VELOCITY; // the server repeats it while the thing flies
            int vx = fresh ? speedX : 0;
            int vy = fresh ? speedY : 0;
            int vz = fresh ? speedZ : 0;
            int[] p = {(int) tick, x, y, z, angle(yaw) << 16 | angle(pitch) << 8 | angle(turn > 0 ? toYaw : yaw),
                    angle(turn > 0 ? toPitch : pitch) | (ground ? GROUND : 0), vx << 16 | vy & 0xFFFF, vz};
            for (int i = 1; i <= POSE; i++) {
                if (i == POSE) {
                    return;
                }
                if (poseCount == 0 || poses[poseCount - POSE + i] != p[i]) {
                    break;
                }
            }
            if (poseCount == poses.length) {
                poses = Arrays.copyOf(poses, Math.max(2 * POSE, poseCount * 2));
            }
            System.arraycopy(p, 0, poses, poseCount, POSE);
            poseCount += POSE;
        }

        private int pose(long tick) {
            int i = poseCount - POSE;
            while (i >= 0 && poses[i] > tick) {
                i -= POSE;
            }
            return i;
        }

        /** A teleport to where it was at mark {@code tick}. */
        byte[] place(long tick) {
            int i = pose(tick);
            return new Out(0x18).varInt(id).i32(poses[i + 1]).i32(poses[i + 2]).i32(poses[i + 3]).u8(poses[i + 4])
                    .u8(poses[i + 5]).u8((poses[i + 5] & GROUND) != 0 ? 1 : 0).done();
        }

        /**
         * The spawn at mark {@code tick}, then what it was turning to and whether it stood on the ground, and its speed
         * if the spawn does not say one (vanilla makes up one for an item).
         */
        List<byte[]> spawn(byte[] packet, long tick) {
            int i = pose(tick);
            if (i < 0 || this.packet == 0x10) {
                return Collections.singletonList(packet);
            }
            boolean speed = this.packet == 0x11;
            byte[] b = packet.clone();
            int at = 1 + RewindFormat.varIntSize(id) + (this.packet == 0x0C ? 16 : this.packet == 0x11 ? 0 : 1);
            at = RewindFormat.putInt(b, at, poses[i + 1]);
            at = RewindFormat.putInt(b, at, poses[i + 2]);
            at = RewindFormat.putInt(b, at, poses[i + 3]);
            int turn = poses[i + 4];
            if (this.packet != 0x11) {
                b[at++] = (byte) (this.packet == 0x0E ? turn >> 8 : turn >> 16);
                b[at++] = (byte) (this.packet == 0x0E ? turn >> 16 : turn >> 8);
                if (this.packet == 0x0E && at + 10 <= b.length) {
                    at = RewindFormat.putInt(b, at + 4, poses[i + 6]);
                    RewindFormat.putShort(b, at, poses[i + 7]);
                } else {
                    speed = this.packet == 0x0E;
                }
            }
            List<byte[]> out = new ArrayList<byte[]>();
            out.add(b);
            out.add(new Out(0x16).varInt(id).u8(turn).u8(poses[i + 5]).u8((poses[i + 5] & GROUND) != 0 ? 1 : 0).done());
            if (speed) {
                out.add(new Out(0x12).varInt(id).i32(poses[i + 6]).u16(poses[i + 7]).done());
            }
            return out;
        }

        private static int angle(float degrees) {
            return Math.round(degrees * 256f / 360f) & 0xFF;
        }

        private static float wrap(float a) {
            a %= 360f;
            return a >= 180f ? a - 360f : a < -180f ? a + 360f : a;
        }
    }

    private static final class Tab {
        Rec add;
        final Rec[] updates = new Rec[4];
    }

    private static final class World {
        final long from;
        /** The first tick a record this history cannot undo or repeat was fed at. */
        long unusable = OPEN;
        final List<Chunk> chunks = new ArrayList<Chunk>();
        final List<Ent> ents = new ArrayList<Ent>();
        final List<Ent> fireballs = new ArrayList<Ent>();
        /** Pairs: tick and breaker, tick and map id. */
        int[] cracks = new int[0];
        int crackCount;
        int[] maps = new int[0];
        int mapCount;

        World(long from) {
            this.from = from;
        }

        boolean fireballFlies(long tick) {
            for (Ent e : fireballs) {
                if (e.from < tick && tick <= e.end) {
                    return true;
                }
            }
            return false;
        }
    }

    private static final class Titles {
        long fedAt;
        int in = 10;
        int stay = 70;
        int out = 20;
        byte[] title;
        byte[] sub;
        int timer;
        long timerFrom;

        Titles at(long tick) {
            Titles t = new Titles();
            t.fedAt = tick;
            t.in = in;
            t.stay = stay;
            t.out = out;
            t.timerFrom = Math.max(0, tick);
            int left = left(tick);
            if (timer > 0 && left <= 0) {
                return t;
            }
            t.title = title;
            t.sub = sub;
            t.timer = left;
            return t;
        }

        int left(long tick) {
            return timer <= 0 ? 0 : (int) Math.max(0, timer - (Math.max(0, tick) - timerFrom));
        }
    }

    private final LoadedRecording recording;
    private final List<Rec> records = new ArrayList<Rec>();
    private final List<World> worlds = new ArrayList<World>();
    private final List<Titles> titles = new ArrayList<Titles>();
    private final List<TickFeeder.Mark> feeds = new ArrayList<TickFeeder.Mark>();
    private long[] marks = new long[256];
    /** Per mark: {@link ViewBob#distanceWalked}, which says where your view is in its swing, and its nausea. */
    private float[] walked = new float[256], nausea = new float[256];
    private int markCount;

    private WorldHistory(LoadedRecording recording) {
        this.recording = recording;
    }

    // ================================================================== reading

    /**
     * The mark to go back to for {@code target} in a world that ran {@code now} ticks: at least {@link #TAIL} ticks
     * before it, in the same recorded world, and not while a fireball flies: the client flies it by a thrust that only
     * its spawn packet has. -1 when only a full rebuild will do.
     */
    long markFor(long target, long now) {
        World w = worldAt(now);
        if (w == null || now > w.unusable) {
            return -1;
        }
        int i = Arrays.binarySearch(marks, 0, markCount, target - TAIL);
        for (i = i >= 0 ? i : -i - 2; i >= 0 && marks[i] > w.from && marks[i] >= target - TAIL - BEFORE_FLIGHT; i--) {
            if (!w.fireballFlies(marks[i])) {
                return marks[i];
            }
        }
        return -1;
    }

    TickFeeder.Mark feed(long tick) {
        int i = Arrays.binarySearch(marks, 0, markCount, tick);
        if (i < 0) {
            throw new IllegalArgumentException("no mark at " + tick);
        }
        return feeds.get(i);
    }

    /** Ticks the title on screen at mark {@code tick} still has to run (0: none). */
    int titleTimer(long tick) {
        Titles t = titlesAt(tick);
        return t == null ? 0 : t.left(tick);
    }

    /** What {@link ViewBob#distanceWalked} is at mark {@code tick}. */
    float walked(long tick) {
        return walked[Arrays.binarySearch(marks, 0, markCount, tick)];
    }

    /** What {@link ViewBob#timeInPortal} is at mark {@code tick}. */
    float nausea(long tick) {
        return nausea[Arrays.binarySearch(marks, 0, markCount, tick)];
    }

    /** Hands over what turns the world after {@code now} ticks into the world at mark {@code tick}. */
    void standing(long tick, long now, Visitor to) {
        World w = worldAt(now);
        long timeUs = recording.timeline().timeOfTick(tick);
        undo(w, now, timeUs, to);
        Set<Long> reset = new HashSet<Long>();
        for (byte[] b : blocks(w, tick, now, reset)) {
            to.record(Kind.APPLY, tick - 1, timeUs, TickFeeder.HEADER, b);
        }
        Set<Long> drawn = new HashSet<Long>();
        for (int i = 0; i + 1 < w.mapCount; i += 2) {
            if (w.maps[i] >= tick && w.maps[i] < now) {
                drawn.add((long) w.maps[i + 1]);
            }
        }
        for (long map : drawn) {
            to.record(Kind.APPLY, tick - 1, timeUs, TickFeeder.HEADER, blankMap((int) map));
        }
        for (Rec r : records) {
            if (!r.standsAt(tick)) {
                continue;
            }
            long age = tick - Math.max(0, r.fedAt);
            byte[] b = r.buf;
            switch (r.type) {
                case TIME:
                    b = agedTime(b, age);
                    break;
                case EFFECT:
                    if (r.endless) { // a weaker one first: the mark is the first one's, the rest the second one's
                        to.record(r.kind, r.fedAt, r.timeUs, r.position, agedEffect(b, 0, true));
                    }
                    b = agedEffect(b, age, false);
                    break;
                case CRACK:
                    if (age >= CRACK_TICKS) {
                        continue;
                    }
                    break;
                case MAP:
                    if (!drawn.contains(r.group)) {
                        continue;
                    }
                    break;
                case PLACE:
                    if (r.standsAt(now) && !reset.contains(r.group)) {
                        continue;
                    }
                    break;
                case SPAWN: {
                    for (byte[] p : r.ent.spawn(b, tick)) {
                        to.record(r.kind, r.fedAt, r.timeUs, r.position, p);
                    }
                    continue;
                }
                case BED: // it moves the player into the bed; the server then moved them on
                    to.record(r.kind, r.fedAt, r.timeUs, r.position, b);
                    b = r.ent.place(tick);
                    break;
                default:
                    break;
            }
            to.record(r.kind, r.fedAt, r.timeUs, r.position, b);
        }
        Titles t = titlesAt(tick);
        if (t != null) {
            to.record(Kind.APPLY, tick - 1, timeUs, TickFeeder.HEADER,
                    new Out(0x45).varInt(2).i32(t.in).i32(t.stay).i32(t.out).done());
            boolean over = t.timer > 0 && t.left(tick) <= 0;
            if (t.title != null && !over) {
                to.record(Kind.APPLY, tick - 1, timeUs, TickFeeder.HEADER, t.title);
            }
            if (t.sub != null && !over) {
                to.record(Kind.APPLY, tick - 1, timeUs, TickFeeder.HEADER, t.sub);
            }
        }
    }

    private World worldAt(long now) {
        for (int i = worlds.size() - 1; i >= 0; i--) {
            if (worlds.get(i).from < now) {
                return worlds.get(i);
            }
        }
        return null;
    }

    private Titles titlesAt(long tick) {
        for (int i = titles.size() - 1; i >= 0; i--) {
            if (titles.get(i).fedAt < tick) {
                return titles.get(i);
            }
        }
        return null;
    }

    private static void undo(World w, long now, long timeUs, Visitor to) {
        int n = 0;
        Out ids = new Out();
        for (Ent e : w.ents) {
            if (e.from < now && now <= e.end) {
                ids.varInt(e.id);
                n++;
            }
        }
        to.record(Kind.APPLY, now - 1, timeUs, TickFeeder.HEADER, new Out(0x13).varInt(n).bytes(ids.done()).done());
        Set<Integer> breakers = new HashSet<Integer>();
        for (int i = 0; i + 1 < w.crackCount; i += 2) {
            if (w.cracks[i] < now && w.cracks[i] >= now - CRACK_TICKS && breakers.add(w.cracks[i + 1])) {
                to.record(Kind.APPLY, now - 1, timeUs, TickFeeder.HEADER,
                        new Out(0x25).varInt(w.cracks[i + 1]).i64(0).u8(0xFF).done());
            }
        }
    }

    /** Chunk unloads, chunk loads and changed blocks; {@code reset} takes the positions of renewed block entities. */
    private List<byte[]> blocks(World w, long tick, long now, Set<Long> reset) {
        List<byte[]> out = new ArrayList<byte[]>();
        for (Chunk c : w.chunks) { // also one loaded again since: vanilla would keep the old one's block entities
            boolean then = c.from < tick && tick <= c.end;
            if (!then && c.from < now && now <= c.end) {
                out.add(new Out(0x21).i32(c.x).i32(c.z).u8(1).u16(0).varInt(0).done());
            }
        }
        for (Chunk c : w.chunks) {
            if (c.from >= tick || tick > c.end) {
                continue;
            }
            Map<Integer, Integer> states = new LinkedHashMap<Integer, Integer>();
            Set<Integer> touched = new HashSet<Integer>();
            if (now <= c.end) { // still the same load: the first write since then knows what was there
                for (int i = 0; i < c.count; i += 3) {
                    if (c.writes[i] < tick || c.writes[i] >= now) {
                        continue;
                    }
                    int at = c.writes[i + 1] & 0xFFFF;
                    if (!states.containsKey(at)) {
                        states.put(at, c.writes[i + 2] >>> 16);
                    }
                    if ((c.writes[i + 1] & TOUCH) != 0) {
                        touched.add(at);
                        reset.add(position(c, at));
                    }
                }
            } else {
                byte[] src = c.header != null ? c.header : recording.payload(c.block);
                Out load = c.mask != 0 ? new Out(0x21).i32(c.x).i32(c.z).u8(1).u16(c.mask).varInt(c.len)
                        : new Out(0x26).u8(0).varInt(1).i32(c.x).i32(c.z).u16(0); // S21 with no section unloads
                out.add(load.bytes(src, c.off, c.len).done());
                for (int i = 0; i < c.count && c.writes[i] < tick; i += 3) {
                    if ((c.writes[i + 1] & TOUCH) == 0) {
                        states.put(c.writes[i + 1], c.writes[i + 2] & 0xFFFF);
                    }
                }
            }
            if (states.isEmpty()) {
                continue;
            }
            Out o = new Out(0x22).i32(c.x).i32(c.z).varInt(states.size() + touched.size());
            for (Map.Entry<Integer, Integer> s : states.entrySet()) {
                int at = s.getKey();
                int packed = (at & 15) << 12 | (at >> 4 & 15) << 8 | at >> 8;
                if (touched.contains(at)) {
                    o.u16(packed).varInt(0); // a new block entity
                }
                o.u16(packed).varInt(s.getValue());
            }
            out.add(o.done());
        }
        return out;
    }

    private static long position(Chunk c, int at) {
        return (c.x * 16L + (at & 15) & 0x3FFFFFF) << 38 | (long) (at >> 8) << 26 | c.z * 16L + (at >> 4 & 15) & 0x3FFFFFF;
    }

    private static byte[] agedTime(byte[] b, long age) {
        long total = RewindFormat.getLong(b, 1);
        long day = RewindFormat.getLong(b, 9);
        return new Out(0x03).i64(total + age).i64(day < 0 ? day : day + age).done(); // negative: the sun stands still
    }

    private static byte[] agedEffect(byte[] b, long age, boolean endless) {
        Cursor c = new Cursor(b, 1, b.length);
        int id = c.varInt();
        int effect = c.u8();
        int amplifier = c.u8();
        int duration = c.varInt();
        return endless ? effect(id, effect, amplifier - 1, MAX_DURATION, c.u8())
                : effect(id, effect, amplifier, (int) Math.max(0, duration - age), c.u8());
    }

    private static byte[] effect(int id, int effect, int amplifier, int duration, int hide) {
        return new Out(0x1D).varInt(id).u8(effect).u8(amplifier).varInt(duration).u8(hide).done();
    }

    private static byte[] blankMap(int id) {
        return new Out(0x34).varInt(id).u8(0).varInt(0).u8(128).u8(128).u8(0).u8(0).varInt(1 << 14)
                .bytes(new byte[1 << 14]).done();
    }

    // ---------------- counts (logs and tests; never contents) ----------------

    int marks() {
        return markCount;
    }

    int kept() {
        return records.size();
    }

    long keptBytes() {
        long n = 0;
        for (Rec r : records) {
            n += r.buf.length;
        }
        for (World w : worlds) {
            for (Chunk c : w.chunks) {
                n += 4L * c.writes.length;
            }
            for (Ent e : w.ents) {
                n += 4L * e.poses.length;
            }
        }
        return n;
    }

    /** Recorded worlds a jump back always rebuilds in, from some tick on. */
    int unusableWorlds() {
        int n = 0;
        for (World w : worlds) {
            n += w.unusable == OPEN ? 0 : 1;
        }
        return n;
    }

    // ================================================================== building

    /**
     * Plays {@code recording} through once.
     *
     * @param known whether a block state id exists in this client (vanilla ignores a write of one that does not)
     */
    static WorldHistory build(LoadedRecording recording, IntPredicate known) {
        WorldHistory h = new WorldHistory(recording);
        TickFeeder feeder = new TickFeeder(recording);
        Builder b = new Builder(h, feeder, known);
        long end = recording.timeline().endTick();
        feeder.feedHeaders(b);
        b.mark(0);
        for (long k = 0; k < end && feeder.state() == TickFeeder.State.RUNNING; k++) {
            feeder.feedForTick(k, b);
            b.ride();
            b.walk(k);
            if ((k + 1) % STEP == 0 || b.world != null && b.world.from == k) {
                b.mark(k + 1);
            }
        }
        for (World w : h.worlds) {
            for (Chunk c : w.chunks) {
                c.sections = null;
                c.writes = Arrays.copyOf(c.writes, c.count);
            }
        }
        return h;
    }

    private static final class Builder implements PacketSink {
        private final WorldHistory h;
        private final TickFeeder feeder;
        private final IntPredicate known;
        /** Begun since the last mark; those alive at the next one are kept. */
        private List<Rec> fresh = new ArrayList<Rec>();

        private World world;
        private int dimension;
        private boolean sky;
        private int selfId;
        private final Rec[] boundaries = new Rec[3];
        private final Map<Long, Chunk> chunks = new HashMap<Long, Chunk>();
        private final Map<Integer, Ent> ents = new HashMap<Integer, Ent>();
        /** Lives of simple "last one wins" records: of the connection, the scoreboard, the world, the camera. */
        private final Map<Object, Rec> connection = new HashMap<Object, Rec>();
        private final Map<Object, Rec> ofWorld = new HashMap<Object, Rec>();
        private final Map<Object, Rec> ofCamera = new HashMap<Object, Rec>();
        private final Map<Long, Map<Integer, Rec>> places = new HashMap<Long, Map<Integer, Rec>>();
        private final Map<Integer, List<Rec>> maps = new HashMap<Integer, List<Rec>>();
        private final Map<UUID, Tab> tabs = new HashMap<UUID, Tab>();
        private final ArrayDeque<Rec> chat = new ArrayDeque<Rec>();
        private Titles title = new Titles();

        private final Map<String, Map<String, Rec>> objectives = new HashMap<String, Map<String, Rec>>();
        private final Rec[] displays = new Rec[256];
        private final String[] displayed = new String[256];
        private final Map<String, Rec[]> teams = new HashMap<String, Rec[]>();
        private final Map<String, String> teamOf = new HashMap<String, String>();
        private final Map<String, Rec> membership = new HashMap<String, Rec>();

        private final Map<Object, Rec> windows = new LinkedHashMap<Object, Rec>();
        private int session;
        private int openWindow = -1;

        private final Set<Ent> riders = new HashSet<Ent>();
        private final ViewBob bob = new ViewBob();
        private final SelfTrackEncoder.State self = new SelfTrackEncoder.State();

        private final ExtCodec.Block block = new ExtCodec.Block();
        private final ExtCodec.Cont cont = new ExtCodec.Cont();

        Builder(WorldHistory h, TickFeeder feeder, IntPredicate known) {
            this.h = h;
            this.feeder = feeder;
            this.known = known;
        }

        // ---------------- lives ----------------

        private long now() {
            return feeder.currentTick();
        }

        private Rec add(Kind kind, byte[] buf, int off, int len) {
            Rec r = new Rec(kind, now(), feeder.recordTimeUs(), feeder.recordIndex(), buf, off, len);
            fresh.add(r);
            return r;
        }

        private Rec add(byte[] packet) {
            return add(Kind.APPLY, packet, 0, packet.length);
        }

        private void end(Rec r) {
            if (r == null || r.end != OPEN) {
                return;
            }
            if (r.holds > 0) {
                r.replaced = true;
            } else {
                r.end = now();
                end(r.follower);
            }
        }

        private void put(Map<Object, Rec> scope, Object key, Rec r) {
            end(r == null ? scope.remove(key) : scope.put(key, r));
        }

        private void endAll(Map<?, Rec> scope) {
            for (Rec r : scope.values()) {
                end(r);
            }
            scope.clear();
        }

        private void unusable() {
            if (world != null && world.unusable == OPEN) {
                world.unusable = now();
            }
        }

        /** The world's tick stops whoever rides. */
        void ride() {
            for (Iterator<Ent> i = riders.iterator(); i.hasNext(); ) {
                Ent e = i.next();
                if (ents.get(e.id) == e && rides(e)) {
                    put(e.parts, 0x1200, null);
                } else {
                    i.remove();
                }
            }
        }

        /** Your step in tick {@code k}, as the camera takes it. */
        void walk(long k) {
            SelfTrack track = h.recording.selfTrack();
            if (world != null && track != null && track.tickState(h.recording.timeline().ticks(), k, self)) {
                bob.step(self.x, self.y, self.z, self.flags, true);
                bob.nausea(confusion(k));
            }
        }

        /** What your nausea has left in tick {@code k}, or -1. */
        private int confusion(long k) {
            Ent you = ents.get(selfId);
            Rec r = you == null ? null : you.parts.get(0x1D00 | CONFUSION);
            if (r == null) {
                return -1;
            }
            Cursor c = new Cursor(r.buf, r.off + 1, r.off + r.len);
            c.varInt();
            c.u8();
            c.u8();
            return (int) Math.max(0, c.varInt() - (k - Math.max(0, r.fedAt)));
        }

        void mark(long tick) {
            if (h.markCount > 0 && h.marks[h.markCount - 1] == tick) {
                return;
            }
            for (Ent e : ents.values()) {
                if (e.lay) {
                    unusable(); // where that put them is vanilla's arithmetic
                }
                e.mark(tick);
            }
            List<Rec> begun = fresh;
            fresh = new ArrayList<Rec>();
            for (Rec r : begun) {
                if (r.end >= tick) {
                    r.keep();
                    h.records.add(r);
                }
            }
            if (h.markCount == h.marks.length) {
                h.marks = Arrays.copyOf(h.marks, h.markCount * 2);
                h.walked = Arrays.copyOf(h.walked, h.markCount * 2);
                h.nausea = Arrays.copyOf(h.nausea, h.markCount * 2);
            }
            h.walked[h.markCount] = bob.distanceWalked();
            h.nausea[h.markCount] = bob.timeInPortal();
            h.marks[h.markCount++] = tick;
            h.feeds.add(feeder.mark());
        }

        // ---------------- the feed ----------------

        @Override
        public boolean apply(int id, byte[] buf, int off, int len) {
            if (id == 0x01 || id == 0x07) {
                return true; // boundary() follows
            }
            try {
                Cursor c = new Cursor(buf, off, off + len);
                c.varInt();
                packet(id, c, buf, off, len);
            } catch (RewindFormat.FormatException e) {
                unusable();
            }
            return true;
        }

        @Override
        public void boundary(int id, byte[] buf, int off, int len) {
            Cursor c = new Cursor(buf, off, off + len);
            c.varInt();
            boolean join = id == 0x01;
            int dim;
            int difficulty;
            if (join) {
                selfId = c.i32();
                c.u8();
                dim = c.i8();
                difficulty = c.u8();
            } else {
                dim = c.i32();
                difficulty = c.u8();
            }
            Rec r = add(Kind.BOUNDARY, buf, off, len);
            bob.reset();
            endAll(ofCamera);
            endAll(windows);
            openWindow = -1;
            if (join) {
                endBoard();
                end(boundaries[0]);
                boundaries[0] = r;
            }
            boolean newWorld = join || world == null || dim != dimension;
            if (newWorld) {
                end(boundaries[1]);
                boundaries[1] = join ? null : r;
                newWorld(dim, difficulty);
            }
            if (boundaries[2] != boundaries[0] && boundaries[2] != boundaries[1]) {
                end(boundaries[2]);
            }
            boundaries[2] = r;
        }

        private void newWorld(int dim, int difficulty) {
            for (Ent e : new ArrayList<Ent>(ents.values())) {
                remove(e);
            }
            endAll(ofWorld);
            for (Chunk c : chunks.values()) {
                c.end = now();
                c.sections = null;
            }
            chunks.clear();
            for (Map<Integer, Rec> p : places.values()) {
                endAll(p);
            }
            places.clear();
            for (List<Rec> m : maps.values()) {
                for (Rec r : m) {
                    end(r);
                }
            }
            maps.clear();
            dimension = dim;
            sky = dim == 0;
            world = new World(now());
            h.worlds.add(world);
            self();
            // what a new WorldClient starts with, so going back undoes a later change of it
            put(ofWorld, "time", typed(add(new Out(0x03).i64(0).i64(0).done()), Type.TIME, 0));
            put(ofWorld, "spawn", add(new Out(0x05).i64(position(8, 64, 8)).done()));
            put(ofWorld, "rain", add(state(2, 0f)));
            put(ofWorld, "rain strength", add(state(7, 0f)));
            put(ofWorld, "thunder", add(state(8, 0f)));
            put(ofWorld, "difficulty", add(new Out(0x41).u8(difficulty).done()));
            put(ofWorld, "border", add(new Out(0x44).varInt(3).f64(0).f64(0).f64(6.0E7).f64(6.0E7).varInt(0)
                    .varInt(29999984).varInt(5).varInt(15).done()));
        }

        private void self() {
            Ent e = new Ent(selfId, now());
            e.self = true;
            e.living = true;
            ents.put(selfId, e);
            world.ents.add(e);
        }

        private static byte[] state(int reason, float value) {
            return new Out(0x2B).u8(reason).i32(Float.floatToRawIntBits(value)).done();
        }

        private static Rec typed(Rec r, Type type, long group) {
            r.type = type;
            r.group = group;
            return r;
        }

        @Override
        public boolean sessionHook(int id, byte[] buf, int off, int len) {
            put(ofCamera, "mode", add(Kind.HOOK, buf, off, len));
            return true;
        }

        /**
         * Windows: a container's slots include the camera's inventory, so a closed window's packets still count until
         * the server sends the whole inventory. They are kept in order, the last one per slot.
         */
        @Override
        public boolean window(int id, byte[] buf, int off, int len) {
            try {
                Cursor c = new Cursor(buf, off, off + len);
                c.varInt();
                window(id, c, add(Kind.WINDOW, buf, off, len));
            } catch (RewindFormat.FormatException e) {
                unusable();
            }
            return true;
        }

        private void window(int id, Cursor c, Rec r) {
            if (id == 0x2D) {
                put(windows, "cursor", null);
                openWindow = c.u8();
                session++;
                put(windows, session + " open", r);
            } else if (id == 0x2E) {
                put(windows, "cursor", null);
                openWindow = -1;
                put(windows, session + " close", r);
            } else {
                int w = c.u8();
                if (w == 0xFF) {
                    put(windows, "cursor", r);
                } else if (id == 0x2F) {
                    put(windows, session + " " + w + " set " + c.i16(), r);
                } else {
                    String prefix = session + " " + w + " ";
                    dropWindows(prefix, true);
                    put(windows, prefix + "all", r);
                }
            }
        }

        /** Ends the window records whose key starts (or does not start) with {@code prefix}; the cursor's stays. */
        private void dropWindows(String prefix, boolean starts) {
            for (Iterator<Map.Entry<Object, Rec>> i = windows.entrySet().iterator(); i.hasNext(); ) {
                Map.Entry<Object, Rec> e = i.next();
                String key = (String) e.getKey();
                if (!key.equals("cursor") && key.startsWith(prefix) == starts) {
                    end(e.getValue());
                    i.remove();
                }
            }
        }

        /** The camera's whole inventory: nothing older counts, except the window open now. */
        private void inventory(byte[] buf, int off, int len) {
            Rec r = add(Kind.APPLY, buf, off, len);
            dropWindows(openWindow < 0 ? "none" : session + " ", false);
            put(windows, "inventory", r);
        }

        @Override
        public void local(int tag, long timeUs, byte[] buf, int off, int len) {
            if (tag != RewindFormat.TAG_BLOCK && tag != RewindFormat.TAG_DIG && tag != RewindFormat.TAG_CONT) {
                return; // the parts read the others from the recording by tick
            }
            try {
                if (tag == RewindFormat.TAG_BLOCK) {
                    block.read(buf, off, len);
                    if (known.test(block.newState)) {
                        write(block.pos, block.newState);
                    }
                    return;
                }
                byte[] b = new Out().u8(tag).bytes(buf, off, len).done();
                Rec r = new Rec(Kind.LOCAL, now(), timeUs, TickFeeder.HEADER, b, 0, b.length);
                if (tag == RewindFormat.TAG_CONT) {
                    cont.read(buf, off, len);
                    if (openWindow != cont.windowId) {
                        return;
                    }
                    put(windows, session + " " + openWindow + " click " + cont.slot, r);
                } else {
                    put(ofCamera, "dig", r);
                }
                fresh.add(r);
            } catch (RewindFormat.FormatException e) {
                unusable();
            }
        }

        @Override
        public void sample(long tick, long timeUs) {
        }

        // ---------------- packets ----------------

        private void packet(int id, Cursor c, byte[] buf, int off, int len) {
            if (world == null) {
                if (id == 0x02 || id == 0x38 || id == 0x45 || id == 0x47) {
                    ofConnection(id, c, buf, off, len);
                }
                return; // vanilla has no world to put it in
            }
            switch (id) {
                case 0x02:
                case 0x38:
                case 0x45:
                case 0x47:
                    ofConnection(id, c, buf, off, len);
                    break;
                case 0x03:
                    put(ofWorld, "time", typed(add(Kind.APPLY, buf, off, len), Type.TIME, 0));
                    break;
                case 0x05:
                    put(ofWorld, "spawn", add(Kind.APPLY, buf, off, len));
                    break;
                case 0x41:
                    put(ofWorld, "difficulty", add(Kind.APPLY, buf, off, len));
                    break;
                case 0x44:
                    border(c, buf, off, len);
                    break;
                case 0x2B:
                    gameState(c.u8(), buf, off, len);
                    break;
                case 0x06:
                case 0x09:
                case 0x1F:
                    put(ofCamera, id, add(Kind.APPLY, buf, off, len));
                    break;
                case 0x2F:
                    c.u8();
                    put(windows, "slot " + c.i16(), add(Kind.APPLY, buf, off, len));
                    break;
                case 0x30:
                    inventory(buf, off, len);
                    break;
                case 0x21:
                case 0x26:
                    chunks(id, c, buf);
                    break;
                case 0x22: {
                    int x = c.i32();
                    int z = c.i32();
                    for (int n = c.length(1 << 16); n > 0; n--) {
                        int at = c.u16();
                        write(position((x << 4) + (at >> 12 & 15), at & 255, (z << 4) + (at >> 8 & 15)), state(c));
                    }
                    break;
                }
                case 0x23: {
                    long pos = c.i64();
                    write(pos, state(c));
                    break;
                }
                case 0x27:
                    explosion(c);
                    break;
                case 0x24:
                case 0x33:
                case 0x35:
                    place(id, c, buf, off, len);
                    break;
                case 0x25:
                    crack(c, buf, off, len);
                    break;
                case 0x34:
                    map(c, buf, off, len);
                    break;
                case 0x3B:
                case 0x3C:
                case 0x3D:
                case 0x3E:
                    board(id, c, buf, off, len);
                    break;
                case 0x04:
                case 0x0C:
                case 0x0D:
                case 0x0E:
                case 0x0F:
                case 0x10:
                case 0x11:
                case 0x12:
                case 0x13:
                case 0x14:
                case 0x15:
                case 0x16:
                case 0x17:
                case 0x18:
                case 0x19:
                case 0x1A:
                case 0x1B:
                case 0x1C:
                case 0x1D:
                case 0x1E:
                case 0x20:
                case 0x49:
                    entity(id, c, buf, off, len);
                    break;
                case 0x0A:
                    bed(c, buf, off, len);
                    break;
                case 0x0B: { // a swing or a hit is over long before the tail ends
                    Ent e = ents.get(c.varInt());
                    if (c.u8() == 2 && e != null && e.parts.containsKey(0x0A00)) {
                        unusable(); // out of bed
                    }
                    break;
                }
                case 0x28:
                case 0x29:
                case 0x2A:
                case 0x2C:
                case 0x42:
                    break;
                default: // it has no rule here
                    unusable();
                    break;
            }
        }

        private int state(Cursor c) {
            int state = c.varInt();
            if (!known.test(state)) {
                throw new RewindFormat.FormatException("block state");
            }
            return state;
        }

        private void ofConnection(int id, Cursor c, byte[] buf, int off, int len) {
            if (id == 0x02) {
                if (buf[off + len - 1] != 2) { // 2: the action bar, 60 ticks
                    chat(add(Kind.APPLY, buf, off, len));
                }
            } else if (id == 0x38) {
                tabList(c, buf);
            } else if (id == 0x45) {
                titles(c, buf, off, len);
            } else {
                put(connection, id, add(Kind.APPLY, buf, off, len));
            }
        }

        private void chat(Rec line) {
            chat.add(line);
            if (chat.size() > CHAT_LINES) {
                end(chat.poll());
            }
        }

        private void border(Cursor c, byte[] buf, int off, int len) {
            int action = c.varInt();
            if (action == 1) {
                c.f64();
                c.f64();
                if (c.varLong() > 0) {
                    unusable(); // it moves by the wall clock
                }
            } else if (action == 3) {
                c.skip(32); // centre, old and new size
                if (c.varLong() > 0) {
                    unusable();
                }
                for (int other : new int[]{0, 2, 4, 5}) {
                    put(ofWorld, "border " + other, null);
                }
            }
            put(ofWorld, action == 3 ? "border" : "border " + (action == 1 ? 0 : action),
                    add(Kind.APPLY, buf, off, len));
        }

        private void gameState(int reason, byte[] buf, int off, int len) {
            if (reason == 1 || reason == 2) {
                put(ofWorld, "rain", add(Kind.APPLY, buf, off, len));
                put(ofWorld, "rain strength", null); // set by the start and the end of rain too
            } else if (reason == 7) {
                put(ofWorld, "rain strength", add(Kind.APPLY, buf, off, len));
            } else if (reason == 8) {
                put(ofWorld, "thunder", add(Kind.APPLY, buf, off, len));
            } else if (reason == 0) {
                chat(add(Kind.APPLY, buf, off, len)); // vanilla prints a line
            } else if (reason != 6 && reason != 10) {
                unusable();
            }
        }

        private void titles(Cursor c, byte[] buf, int off, int len) {
            int action = c.varInt();
            Titles t = title.at(now());
            byte[] raw = Arrays.copyOfRange(buf, off, off + len);
            if (action == 0) {
                t.title = raw;
                t.timer = t.in + t.stay + t.out;
            } else if (action == 1) {
                t.sub = raw;
            } else if (action == 2) {
                int in = c.i32();
                int stay = c.i32();
                int out = c.i32();
                if (in < 0 && stay < 0 && out < 0) {
                    t.title = null;
                    t.sub = null;
                    t.timer = 0;
                } else {
                    t.in = in >= 0 ? in : t.in;
                    t.stay = stay >= 0 ? stay : t.stay;
                    t.out = out >= 0 ? out : t.out;
                    if (t.timer > 0) {
                        t.timer = t.in + t.stay + t.out;
                    }
                }
            } else if (action == 3) { // read from the wire, vanilla takes it for times of 0: the texts stay, unseen
                t.in = 0;
                t.stay = 0;
                t.out = 0;
                t.timer = 0;
            } else if (action == 4) {
                t.title = null;
                t.timer = t.in + t.stay + t.out;
                t.in = 10;
                t.stay = 70;
                t.out = 20;
            } else {
                unusable();
            }
            title = t;
            h.titles.add(t);
        }

        // ---------------- tab list ----------------

        private void tabList(Cursor c, byte[] buf) {
            int action = c.varInt();
            for (int n = c.length(1 << 16); n > 0; n--) {
                int from = c.pos();
                UUID who = new UUID(c.i64(), c.i64());
                if (action == 0) {
                    c.string(MAX_STRING);
                    for (int p = c.length(1 << 10); p > 0; p--) {
                        c.string(MAX_STRING);
                        c.string(MAX_STRING);
                        if (c.u8() != 0) {
                            c.string(MAX_STRING);
                        }
                    }
                    c.varInt();
                    c.varInt();
                    if (c.u8() != 0) {
                        c.string(MAX_STRING);
                    }
                } else if (action == 1 || action == 2) {
                    c.varInt();
                } else if (action == 3) {
                    if (c.u8() != 0) {
                        c.string(MAX_STRING);
                    }
                } else if (action != 4) {
                    throw new RewindFormat.FormatException("tab action");
                }
                Tab t = tabs.get(who);
                if (action != 0 && t == null) {
                    continue;
                }
                if (action == 0 && t != null) { // the old entry goes first, for an entity still there that needs it
                    t.add.follower = add(new Out(0x38).varInt(4).varInt(1).bytes(buf, from, 16).done());
                }
                Rec r = add(new Out(0x38).varInt(action).varInt(1).bytes(buf, from, c.pos() - from).done());
                if (action == 1 || action == 2 || action == 3) {
                    end(t.updates[action]);
                    t.updates[action] = r;
                    continue;
                }
                if (t != null) {
                    if (action == 4) {
                        t.add.follower = r; // counts only while the entry does, for an entity spawned with it
                    }
                    end(t.add);
                    for (Rec u : t.updates) {
                        end(u);
                    }
                    tabs.remove(who);
                }
                if (action == 0) {
                    t = new Tab();
                    t.add = r;
                    tabs.put(who, t);
                }
            }
        }

        // ---------------- scoreboard ----------------

        private void endBoard() {
            for (Map<String, Rec> o : objectives.values()) {
                endAll(o);
            }
            objectives.clear();
            for (int i = 0; i < displays.length; i++) {
                display(i, null, null);
            }
            for (Rec[] t : teams.values()) {
                end(t[0]);
                end(t[1]);
            }
            teams.clear();
            teamOf.clear();
            endAll(membership);
        }

        private void display(int slot, String objective, Rec r) {
            end(displays[slot]);
            displays[slot] = r;
            displayed[slot] = objective;
        }

        private void board(int id, Cursor c, byte[] buf, int off, int len) {
            if (id == 0x3B) {
                String name = c.string(MAX_STRING);
                int mode = c.u8();
                Map<String, Rec> o = objectives.get(name);
                if ((mode == 0) != (o == null)) {
                    return; // vanilla throws: a second one, or none to change
                }
                if (mode == 0) {
                    o = new HashMap<String, Rec>();
                    objectives.put(name, o);
                    o.put("\0", add(Kind.APPLY, buf, off, len));
                } else if (mode == 1) {
                    endAll(o);
                    objectives.remove(name);
                    for (int i = 0; i < displays.length; i++) {
                        if (name.equals(displayed[i])) {
                            display(i, null, null);
                        }
                    }
                } else if (mode == 2) {
                    end(o.put("\0\0", add(Kind.APPLY, buf, off, len)));
                }
            } else if (id == 0x3C) {
                String line = c.string(MAX_STRING);
                int action = c.varInt();
                String name = c.string(MAX_STRING);
                if (action == 0) {
                    if (objectives.containsKey(name)) {
                        end(objectives.get(name).put(line, add(Kind.APPLY, buf, off, len)));
                    }
                } else if (name.isEmpty()) {
                    for (Map<String, Rec> o : objectives.values()) {
                        end(o.remove(line));
                    }
                } else if (objectives.containsKey(name)) {
                    end(objectives.get(name).remove(line));
                }
            } else if (id == 0x3D) {
                int slot = c.u8();
                String name = c.string(MAX_STRING);
                boolean shows = objectives.containsKey(name);
                display(slot, shows ? name : null, shows ? add(Kind.APPLY, buf, off, len) : null);
            } else {
                team(c, buf);
            }
        }

        private void team(Cursor c, byte[] buf) {
            int from = c.pos();
            String name = c.string(MAX_STRING);
            int nameEnd = c.pos();
            int mode = c.u8();
            Rec[] t = teams.get(name);
            if ((mode == 0) != (t == null) && mode != 3) {
                return; // vanilla throws
            }
            int infoFrom = c.pos();
            if (mode == 0 || mode == 2) {
                c.string(MAX_STRING);
                c.string(MAX_STRING);
                c.string(MAX_STRING);
                c.u8();
                c.string(MAX_STRING);
                c.u8();
                Out o = new Out(0x3E).bytes(buf, from, nameEnd - from).u8(mode).bytes(buf, infoFrom, c.pos() - infoFrom);
                if (mode == 0) {
                    t = new Rec[]{add(o.varInt(0).done()), null};
                    teams.put(name, t);
                } else {
                    end(t[1]);
                    t[1] = add(o.done());
                }
            }
            if (mode == 1) {
                end(t[0]);
                end(t[1]);
                teams.remove(name);
                for (Iterator<Map.Entry<String, String>> i = teamOf.entrySet().iterator(); i.hasNext(); ) {
                    Map.Entry<String, String> e = i.next();
                    if (name.equals(e.getValue())) {
                        end(membership.remove(e.getKey()));
                        i.remove();
                    }
                }
                return;
            }
            if (mode == 2 || t == null) {
                return;
            }
            for (int n = c.length(1 << 16); n > 0; n--) {
                int at = c.pos();
                String who = c.string(MAX_STRING);
                if (mode == 4) {
                    if (!name.equals(teamOf.get(who))) {
                        return; // vanilla throws and leaves the rest
                    }
                    teamOf.remove(who);
                    end(membership.remove(who));
                } else {
                    teamOf.put(who, name);
                    end(membership.put(who, add(new Out(0x3E).bytes(buf, from, nameEnd - from).u8(3).varInt(1)
                            .bytes(buf, at, c.pos() - at).done())));
                }
            }
        }

        // ---------------- entities ----------------

        private void entity(int id, Cursor c, byte[] buf, int off, int len) {
            switch (id) {
                case 0x0C:
                case 0x0E:
                case 0x0F:
                case 0x10:
                case 0x11:
                    spawn(id, c, buf, off, len);
                    return;
                case 0x13:
                    for (int n = c.length(1 << 16); n > 0; n--) {
                        destroy(ents.get(c.varInt()));
                    }
                    return;
                case 0x0D:
                    destroy(ents.get(c.varInt()));
                    return;
                default:
                    break;
            }
            Ent e = ents.get(id == 0x1A || id == 0x1B ? c.i32() : c.varInt());
            if (e == null) {
                return;
            }
            int key = id << 8;
            switch (id) {
                case 0x04:
                    put(e.parts, key | c.i16() & 0xFF, add(Kind.APPLY, buf, off, len));
                    break;
                case 0x12:
                    if (e.packet == 0x0E || e.packet == 0x11) {
                        e.speedX = c.i16();
                        e.speedY = c.i16();
                        e.speedZ = c.i16();
                        e.speedFrom = Math.max(0, now());
                        e.moved = true;
                    } else if (e.packet == 0x0C) { // vanilla keeps a player's last one: it bends the view from them
                        put(e.parts, key, add(Kind.APPLY, buf, off, len));
                    }
                    break;
                case 0x14:
                case 0x15:
                case 0x16:
                case 0x17:
                case 0x18:
                    move(e, id, c);
                    break;
                case 0x19:
                case 0x49:
                    put(e.parts, key, add(Kind.APPLY, buf, off, len));
                    break;
                case 0x1A:
                    if (c.u8() == 3) { // dead; the others are moments
                        put(e.parts, key, add(Kind.APPLY, buf, off, len));
                    }
                    break;
                case 0x1B: {
                    int to = c.i32();
                    int leash = c.u8();
                    if (leash == 0) {
                        e.lay |= to == -1 && rides(e);
                        riders.add(e);
                    }
                    put(e.parts, key | leash, to == -1 ? null : add(Kind.APPLY, buf, off, len));
                    break;
                }
                case 0x1C:
                    metadata(e, c, buf);
                    break;
                case 0x1D:
                    effect(e, c);
                    break;
                case 0x1E:
                    put(e.parts, 0x1D00 | c.u8(), null);
                    break;
                default: // 20
                    for (int n = c.i32(); n > 0; n--) {
                        int from = c.pos();
                        String name = c.string(MAX_STRING);
                        c.f64();
                        c.skip(25 * c.length(1 << 10));
                        put(e.parts, name, add(new Out(0x20).varInt(e.id).i32(1).bytes(buf, from, c.pos() - from)
                                .done()));
                    }
                    break;
            }
        }

        private void spawn(int id, Cursor c, byte[] buf, int off, int len) {
            Ent e = new Ent(c.varInt(), now());
            e.packet = id;
            if (id == 0x0C) {
                Tab t = tabs.get(new UUID(c.i64(), c.i64()));
                if (t == null) {
                    return; // vanilla throws
                }
                e.tab = t.add;
            } else if (id != 0x11 && id != 0x10) {
                e.type = c.u8();
            }
            if (id == 0x0E && e.type == 70) {
                unusable(); // the client takes the block away by itself
            }
            e.living = id == 0x0C || id == 0x0F || id == 0x0E && e.type == 78;
            if (id != 0x10) {
                e.x = c.i32();
                e.y = c.i32();
                e.z = c.i32();
            }
            if (id != 0x10 && id != 0x11) {
                float a = c.i8() * 360 / 256f;
                float b = c.i8() * 360 / 256f;
                e.yaw = id == 0x0E ? b : a;
                e.pitch = id == 0x0E ? a : b;
            }
            if (id == 0x0E && c.i32() > 0) {
                e.speedX = c.i16();
                e.speedY = c.i16();
                e.speedZ = c.i16();
                e.speedFrom = Math.max(0, now());
            }
            remove(ents.get(e.id)); // vanilla replaces one with the same id
            if (e.tab != null) {
                e.tab.holds++;
            }
            Rec r = typed(add(Kind.APPLY, buf, off, len), Type.SPAWN, 0);
            r.ent = e;
            put(e.parts, "spawn", r);
            ents.put(e.id, e);
            world.ents.add(e);
            if (id == 0x0E && (e.type == 63 || e.type == 64 || e.type == 66)) { // large, small, a wither's skull
                world.fireballs.add(e);
            }
        }

        private void remove(Ent e) {
            if (e == null) {
                return;
            }
            e.end = now();
            endAll(e.parts);
            ents.remove(e.id);
            if (e.tab != null && --e.tab.holds == 0 && e.tab.replaced) {
                end(e.tab);
            }
        }

        /** Bodies: Hypixel lays a player in a bed it put there for them, then moves them to the place. */
        private void bed(Cursor c, byte[] buf, int off, int len) {
            Ent e = ents.get(c.varInt());
            long pos = c.i64();
            int y = (int) (pos >> 26 & 0xFFF);
            Chunk chunk = chunks.get(key((int) (pos >> 38) >> 4, (int) (pos << 38 >> 38) >> 4));
            if (e == null || e.packet != 0x0C || chunk == null || y > 255
                    || chunk.get(y << 8 | ((int) (pos << 38 >> 38) & 15) << 4 | (int) (pos >> 38) & 15) >> 4 != 26) {
                unusable(); // vanilla throws half way
                return;
            }
            Rec r = typed(add(Kind.APPLY, buf, off, len), Type.BED, pos);
            r.ent = e;
            put(e.parts, 0x0A00, r);
            e.lay = true;
        }

        private boolean rides(Ent e) {
            Rec r = e.parts.get(0x1B00);
            return r != null && ents.containsKey(RewindFormat.getInt(r.buf, r.off + 5));
        }

        /** The server took it away; the recorded player's puppet comes back at the next sample. */
        private void destroy(Ent e) {
            remove(e);
            if (e != null && e.self) {
                self();
            }
        }

        private void move(Ent e, int id, Cursor c) {
            if (e.self) {
                return;
            }
            e.settle(now());
            if (id == 0x18) {
                e.x = c.i32();
                e.y = c.i32();
                e.z = c.i32();
            } else if (id == 0x15 || id == 0x17) {
                e.x += c.i8();
                e.y += c.i8();
                e.z += c.i8();
            }
            e.lay = false;
            e.toYaw = e.yaw;
            e.toPitch = e.pitch;
            if (id >= 0x16) {
                e.toYaw = c.i8() * 360 / 256f;
                e.toPitch = c.i8() * 360 / 256f;
            }
            e.turn = e.living ? 3 : 0;
            if (!e.living) {
                e.yaw = e.toYaw;
                e.pitch = e.toPitch;
            }
            e.ground = c.hasMore() && c.u8() != 0;
            e.moved = true;
        }

        private void metadata(Ent e, Cursor c, byte[] buf) {
            while (true) {
                int from = c.pos();
                int head = c.u8();
                if (head == 0x7F) {
                    return;
                }
                switch (head >> 5) {
                    case 0:
                        c.skip(1);
                        break;
                    case 1:
                        c.skip(2);
                        break;
                    case 2:
                    case 3:
                        c.skip(4);
                        break;
                    case 4:
                        c.string(MAX_STRING);
                        break;
                    case 5:
                        c.skip(RecordingReader.itemSlotLength(buf, c.pos(), c.end()));
                        break;
                    default:
                        c.skip(12);
                        break;
                }
                put(e.parts, 0x1C00 | head & 31, add(new Out(0x1C).varInt(e.id).bytes(buf, from, c.pos() - from)
                        .u8(0x7F).done()));
            }
        }

        /** Vanilla combines an effect with the one already there: a weaker or shorter one does not replace it. */
        private void effect(Ent e, Cursor c) {
            int effect = c.u8();
            int amplifier = c.i8();
            int duration = c.varInt();
            int hide = c.u8();
            Rec old = e.parts.get(0x1D00 | effect);
            if (old != null) {
                Cursor o = new Cursor(old.buf, old.off + 1, old.off + old.len);
                o.varInt();
                o.u8();
                int oldAmplifier = o.i8();
                int left = (int) Math.max(0, o.varInt() - (now() - Math.max(0, old.fedAt)));
                if (amplifier < oldAmplifier || amplifier == oldAmplifier && duration <= left) {
                    amplifier = oldAmplifier;
                    duration = left;
                }
            }
            Rec r = typed(add(WorldHistory.effect(e.id, effect, amplifier, duration, hide)), Type.EFFECT, 0);
            r.endless = old == null ? duration == MAX_DURATION : old.endless;
            put(e.parts, 0x1D00 | effect, r);
        }

        // ---------------- blocks ----------------

        private static long key(int x, int z) {
            return (long) x << 32 | z & 0xFFFFFFFFL;
        }

        private static long position(int x, int y, int z) {
            return (x & 0x3FFFFFFL) << 38 | (y & 0xFFFL) << 26 | z & 0x3FFFFFFL;
        }

        private void chunks(int id, Cursor c, byte[] buf) {
            boolean header = feeder.recordIndex() == TickFeeder.HEADER;
            if (id == 0x21) {
                int x = c.i32();
                int z = c.i32();
                boolean full = c.u8() != 0;
                int mask = c.u16();
                int size = c.length(1 << 21);
                if (full) {
                    unload(x, z);
                }
                if (full && mask == 0) {
                    return;
                }
                Chunk chunk = full ? new Chunk(x, z, now(), header ? buf : null, header ? -1 : feeder.recordBlock(),
                        c.pos(), size, mask) : chunks.get(key(x, z));
                if (chunk != null) {
                    read(chunk, buf, c.pos(), size, mask, full);
                }
                return;
            }
            boolean light = c.u8() != 0;
            int n = c.length(1 << 12);
            int[] at = new int[n * 3];
            for (int i = 0; i < at.length; i += 3) {
                at[i] = c.i32();
                at[i + 1] = c.i32();
                at[i + 2] = c.u16();
            }
            for (int i = 0; i < at.length; i += 3) {
                int size = Integer.bitCount(at[i + 2]) * (8192 + 2048 + (light ? 2048 : 0)) + 256;
                unload(at[i], at[i + 1]);
                read(new Chunk(at[i], at[i + 1], now(), header ? buf : null, header ? -1 : feeder.recordBlock(),
                        c.pos(), size, at[i + 2]), buf, c.pos(), size, at[i + 2], true);
                c.skip(size);
            }
        }

        private void unload(int x, int z) {
            Chunk old = chunks.remove(key(x, z));
            if (old == null) {
                return;
            }
            old.end = now();
            old.sections = null;
            for (Iterator<Map.Entry<Long, Map<Integer, Rec>>> i = places.entrySet().iterator(); i.hasNext(); ) {
                Map.Entry<Long, Map<Integer, Rec>> e = i.next();
                if ((int) (e.getKey() >> 38) >> 4 == x && (int) (e.getKey() << 38 >> 38) >> 4 == z) {
                    endAll(e.getValue());
                    i.remove();
                }
            }
        }

        /** A full load fills a new chunk; a partial one replaces sections, which is so many block changes. */
        private void read(Chunk chunk, byte[] buf, int off, int size, int mask, boolean full) {
            int sections = Integer.bitCount(mask);
            if (size != sections * (8192 + 2048 + (sky ? 2048 : 0)) + (full ? 256 : 0) || off + size > buf.length) {
                throw new RewindFormat.FormatException("chunk size");
            }
            int p = off;
            for (int y = 0; y < 16; y++) {
                if ((mask & 1 << y) == 0) {
                    continue;
                }
                char[] s = full ? new char[4096] : null;
                for (int i = 0; i < 4096; i++, p += 2) {
                    int state = buf[p] & 0xFF | (buf[p + 1] & 0xFF) << 8;
                    if (!known.test(state)) {
                        state = 0; // as vanilla reads it
                    }
                    if (full) {
                        s[i] = (char) state;
                    } else {
                        write(chunk, y << 12 | i, state);
                    }
                }
                if (full) {
                    chunk.sections[y] = s;
                }
            }
            if (full) {
                chunks.put(key(chunk.x, chunk.z), chunk);
                world.chunks.add(chunk);
            }
        }

        private void write(long pos, int state) {
            int x = (int) (pos >> 38);
            int y = (int) (pos >> 26 & 0xFFF);
            int z = (int) (pos << 38 >> 38);
            Chunk c = chunks.get(key(x >> 4, z >> 4));
            if (c != null && y < 256) {
                write(c, y << 8 | (z & 15) << 4 | x & 15, state);
            }
        }

        private void write(Chunk c, int at, int state) {
            int before = c.get(at);
            c.set(now(), at, state);
            if (before >> 4 != state >> 4) { // another block: its block entity is gone
                Map<Integer, Rec> p = places.remove(WorldHistory.position(c, at));
                if (p != null) {
                    endAll(p);
                }
            }
        }

        private void explosion(Cursor c) {
            int x = (int) c.f32();
            int y = (int) c.f32();
            int z = (int) c.f32();
            c.f32();
            for (int n = c.i32(); n > 0; n--) {
                int px = x + c.i8();
                int py = y + c.i8();
                int pz = z + c.i8();
                write(position(px, py, pz), 0);
            }
        }

        private void place(int id, Cursor c, byte[] buf, int off, int len) {
            long pos = c.i64();
            int x = (int) (pos >> 38);
            int y = (int) (pos >> 26 & 0xFFF);
            int z = (int) (pos << 38 >> 38);
            Chunk chunk = chunks.get(key(x >> 4, z >> 4));
            int at = y << 8 | (z & 15) << 4 | x & 15;
            int block = chunk == null || y > 255 ? 0 : chunk.get(at) >> 4;
            boolean counts = true;
            if (id == 0x24) {
                c.u8();
                counts = c.u8() != 0;
                int type = c.varInt();
                if (type == 25) {
                    return; // a note
                }
                if (type == 29 || type == 33) {
                    unusable(); // the client moves the blocks by itself
                    return;
                }
            } else if (id == 0x33 && block != 63 && block != 68) {
                chat(add(Kind.APPLY, buf, off, len)); // vanilla prints that it found no sign
                return;
            }
            if (block == 0) {
                return;
            }
            chunk.log(now(), at | TOUCH, chunk.get(at), chunk.get(at));
            Map<Integer, Rec> p = places.get(pos);
            if (p == null) {
                p = new HashMap<Integer, Rec>();
                places.put(pos, p);
            }
            end(counts ? p.put(id, typed(add(Kind.APPLY, buf, off, len), Type.PLACE, pos)) : p.remove(id));
        }

        private void crack(Cursor c, byte[] buf, int off, int len) {
            int breaker = c.varInt();
            c.i64();
            int stage = c.u8();
            world.cracks = grow(world.cracks, world.crackCount);
            world.cracks[world.crackCount++] = (int) now();
            world.cracks[world.crackCount++] = breaker;
            put(ofWorld, "crack " + breaker,
                    stage < 10 ? typed(add(Kind.APPLY, buf, off, len), Type.CRACK, breaker) : null);
        }

        private void map(Cursor c, byte[] buf, int off, int len) {
            int id = c.varInt();
            c.u8();
            c.skip(3 * c.length(1 << 10));
            int columns = c.u8();
            int rows = columns == 0 ? 0 : c.u8();
            world.maps = grow(world.maps, world.mapCount);
            world.maps[world.mapCount++] = (int) now();
            world.maps[world.mapCount++] = id;
            List<Rec> m = maps.get(id);
            if (m == null) {
                m = new ArrayList<Rec>();
                maps.put(id, m);
            }
            if (columns == 128 && rows == 128) {
                for (Rec r : m) {
                    end(r);
                }
                m.clear();
            } else if (!m.isEmpty() && m.get(m.size() - 1).icons) {
                end(m.remove(m.size() - 1)); // every map packet brings all icons
            }
            Rec r = typed(add(Kind.APPLY, buf, off, len), Type.MAP, id);
            r.icons = columns == 0;
            m.add(r);
        }

        private static int[] grow(int[] a, int count) {
            return count + 2 > a.length ? Arrays.copyOf(a, Math.max(16, a.length * 2)) : a;
        }
    }

    /** Writes one packet. */
    private static final class Out {
        private byte[] b = new byte[32];
        private int n;

        Out() {
        }

        Out(int packetId) {
            varInt(packetId);
        }

        private int room(int more) {
            if (n + more > b.length) {
                b = Arrays.copyOf(b, Math.max(b.length * 2, n + more));
            }
            int at = n;
            n += more;
            return at;
        }

        Out varInt(int v) {
            int at = room(RewindFormat.varIntSize(v));
            RewindFormat.putVarInt(b, at, v);
            return this;
        }

        Out u8(int v) {
            int at = room(1);
            b[at] = (byte) v;
            return this;
        }

        Out u16(int v) {
            int at = room(2);
            RewindFormat.putShort(b, at, v);
            return this;
        }

        Out i32(int v) {
            int at = room(4);
            RewindFormat.putInt(b, at, v);
            return this;
        }

        Out i64(long v) {
            int at = room(8);
            RewindFormat.putLong(b, at, v);
            return this;
        }

        Out f64(double v) {
            int at = room(8);
            RewindFormat.putDouble(b, at, v);
            return this;
        }

        Out bytes(byte[] src) {
            return bytes(src, 0, src.length);
        }

        Out bytes(byte[] src, int off, int len) {
            int at = room(len);
            System.arraycopy(src, off, b, at, len);
            return this;
        }

        byte[] done() {
            return n == b.length ? b : Arrays.copyOf(b, n);
        }
    }
}
