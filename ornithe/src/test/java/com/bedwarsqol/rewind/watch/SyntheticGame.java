package com.bedwarsqol.rewind.watch;

import com.bedwarsqol.rewind.RecordingReader;
import com.bedwarsqol.rewind.RewindFormat;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

/**
 * A made-up recording that does a bit of everything a game's packets do, a few of them in every tick, from a seed: blocks
 * and chunks that come, change and go; players, mobs, stands and items; scoreboard, teams and tab list; chat, titles,
 * effects, maps, inventory and world state; packets about things that are not there. A respawn in the same world a third
 * of the way in, another world two thirds in. Invented names only.
 */
final class SyntheticGame {

    static final long ORIGIN = 9_000_000L;
    static final int TICKS = 1500;
    static final int RESPAWN = 500;
    static final int OTHER_WORLD = 1000;

    private static final int[] BLOCKS = {0, 0, 16, 35 << 4 | 3, 35 << 4 | 14, 50 << 4 | 5, 89 << 4, 54 << 4 | 3,
            63 << 4 | 4, 144 << 4 | 1, 24 << 4, 121 << 4, 20 << 4, 9 << 4, 85 << 4};
    private static final int SELF = 42;

    private final Random random;
    private final TickFeederTest.Rec rec = new TickFeederTest.Rec();
    private long time;
    private boolean sky = true;
    /** Chunks the server has sent: it says nothing about blocks elsewhere. */
    private final Set<Long> loaded = new HashSet<Long>();
    private final List<Integer> living = new ArrayList<Integer>();
    /** Those of them with arms (vanilla never ends a villager's or an armour stand's swing). */
    private static final int FIREBALL = 7000;
    private int flightEnds;
    private final List<Integer> actors = new ArrayList<Integer>();
    private final List<Integer> stands = new ArrayList<Integer>();
    private final Map<Integer, Integer> seated = new HashMap<Integer, Integer>();
    private final List<Integer> all = new ArrayList<Integer>();
    private int nextId = 100;

    private SyntheticGame(long seed) {
        random = new Random(seed);
    }

    static LoadedRecording write(File dir, long seed) throws IOException {
        SyntheticGame g = new SyntheticGame(seed);
        g.play();
        return g.rec.load(dir, ORIGIN + 20 * Timeline.TICK_US, ORIGIN + TICKS * Timeline.TICK_US);
    }

    private void play() {
        rec.segment(1, new byte[][]{RecordingFixture.joinGame(0), Pk.time(100, 6000)}, null);
        time = ORIGIN;
        add(RecordingFixture.joinGame(0));
        world();
        for (int t = 0; t < TICKS; t++) {
            time = ORIGIN + t * Timeline.TICK_US;
            rec.tick(time);
            if (t == RESPAWN) {
                add(RecordingFixture.respawn(0));
            } else if (t == OTHER_WORLD) {
                add(RecordingFixture.respawn(1)); // no sky there
                sky = false;
                living.clear();
                actors.clear();
                stands.clear();
                seated.clear();
                all.clear();
                loaded.clear();
                world();
            }
            if (t % 20 == 0) {
                add(Pk.time(100 + t, 6000 + t));
            }
            for (int n = random.nextInt(6); n > 0; n--) {
                event();
            }
            fireball(t);
        }
    }

    private void add(byte[] packet) {
        rec.at(time, packet);
    }

    private void world() {
        for (int x = -2; x <= 2; x++) {
            for (int z = -2; z <= 2; z++) {
                chunk(x, z, 1 + random.nextInt(2));
            }
        }
        for (int i = 0; i < 4; i++) {
            tab(i);
            spawnPlayer(i);
        }
        add(new Pk(0x3B).str("side").b(0).str("Title").str("integer").done());
        add(new Pk(0x3D).b(1).str("side").done());
    }

    private void chunk(int x, int z, int sections) {
        add(sections == 0 || random.nextBoolean() ? Pk.bulk(x, z, sections, 16, sky)
                : Pk.chunk(x, z, sections, 16, sky));
        loaded.add((long) x << 32 | z & 0xFFFFFFFFL);
    }

    private boolean loaded(int x, int z) {
        return loaded.contains((long) (x >> 4) << 32 | (z >> 4) & 0xFFFFFFFFL);
    }

    // ---------------- one event ----------------

    private void event() {
        int kind = random.nextInt(36);
        int id = all.isEmpty() || random.nextInt(20) == 0 ? 9999 : all.get(random.nextInt(all.size()));
        int mob = living.isEmpty() ? 9999 : living.get(random.nextInt(living.size()));
        int x = random.nextInt(80) - 40;
        int y = 1 + random.nextInt(12);
        int z = random.nextInt(80) - 32;
        if (kind < 6 && kind != 4 && !(loaded(x, z) && loaded(x + 1, z))) {
            return;
        }
        switch (kind) {
            case 0: case 1: case 2:
                add(Pk.block(x, y, z, pick(BLOCKS)));
                break;
            case 3: {
                int n = 1 + random.nextInt(12);
                Pk p = new Pk(0x22).i(x >> 4).i(z >> 4).var(n);
                for (int i = 0; i < n; i++) {
                    p.s(random.nextInt(256) << 8 | 1 + random.nextInt(12)).var(pick(BLOCKS));
                }
                add(p.done());
                break;
            }
            case 4:
                if (random.nextInt(3) == 0 && x < 32) { // the items lie further out
                    if (random.nextInt(3) == 0) {
                        add(Pk.unload(x >> 4, z >> 4));
                        loaded.remove((long) (x >> 4) << 32 | (z >> 4) & 0xFFFFFFFFL);
                    } else {
                        chunk(x >> 4, z >> 4, random.nextInt(2));
                    }
                }
                break;
            case 5:
                add(new Pk(0x27).f(x).f(y).f(z).f(3f).i(2).b(0, 0, 0).b(1, -1, 0).f(0f).f(0f).f(0f).done());
                break;
            case 6:
                spawn(x, y, z);
                break;
            case 7:
                if (random.nextInt(3) == 0) {
                    living.remove((Integer) id);
                    actors.remove((Integer) id);
                    stands.remove((Integer) id);
                    seated.remove(id);
                    for (int rider : new ArrayList<Integer>(seated.keySet())) {
                        if (seated.get(rider) == id) {
                            seated.remove(rider);
                            getUp(rider);
                        }
                    }
                    add(Pk.destroy(id));
                    all.remove((Integer) id);
                }
                break;
            case 8: case 9: case 10:
                if (living.contains(id)) {
                    add(new Pk(0x17).var(id).b(step(), step() / 4, step(), step(), step(), 1).done());
                }
                break;
            case 11:
                if (living.contains(id)) {
                    add(new Pk(0x18).var(id).i(Pk.at(x)).i(Pk.at(y)).i(Pk.at(z)).b(step(), step(), 1).done());
                }
                break;
            case 12:
                add(new Pk(0x19).var(mob).b(step()).done());
                break;
            case 13:
                add(new Pk(0x04).var(mob).s(random.nextInt(5)).raw(item()).done());
                break;
            case 14:
                add(new Pk(0x1C).var(mob).b(0x00, random.nextInt(2) * 2).b(0x7F).done()); // sneaks
                break;
            case 15: {
                int effect = pick(new int[]{1, 5, 8, 9, 14});
                int who = effect == 9 ? SELF : mob; // nausea bends your own view
                add(random.nextInt(4) == 0 ? new Pk(0x1E).var(who).b(effect).done()
                        : Pk.effect(who, effect, random.nextInt(3), pick(new int[]{40, 300, 32767})));
                break;
            }
            case 16:
                add(new Pk(0x20).var(mob).i(1).str("generic.movementSpeed").d(0.1 + random.nextInt(9) / 100.0).var(0)
                        .done());
                break;
            case 17:
                if (actors.contains(mob)) {
                    add(new Pk(0x0B).var(mob).b(0).done());
                }
                break;
            case 18:
                add(random.nextInt(6) == 0 ? new Pk(0x02).text("bar").b(2).done()
                        : Pk.chat("line " + random.nextInt(1000)));
                break;
            case 19:
                title();
                break;
            case 20: case 21: {
                String line = "line" + random.nextInt(8);
                add(random.nextInt(3) == 0 ? new Pk(0x3C).str(line).var(1).str("side").done()
                        : new Pk(0x3C).str(line).var(0).str("side").var(random.nextInt(15)).done());
                break;
            }
            case 22:
                team();
                break;
            case 23:
                objective();
                break;
            case 24: {
                int who = random.nextInt(8);
                Pk p = new Pk(0x38);
                int action = random.nextInt(5);
                if (action == 0) {
                    tab(who);
                    break;
                }
                p.var(action).var(1).uuid(player(who));
                if (action == 1) {
                    p.var(random.nextInt(3));
                } else if (action == 2) {
                    p.var(random.nextInt(300));
                } else if (action == 3) {
                    p.b(1).text("Shown " + random.nextInt(9));
                }
                add(p.done());
                break;
            }
            case 25:
                add(new Pk(0x47).text("top " + random.nextInt(9)).text("bottom").done());
                break;
            case 26:
                add(random.nextBoolean() ? new Pk(0x2F).b(0).s(random.nextInt(45)).raw(item()).done() : inventory());
                break;
            case 27:
                add(random.nextBoolean() ? new Pk(0x06).f(1 + random.nextInt(20)).var(20).f(0f).done()
                        : random.nextBoolean() ? new Pk(0x1F).f(0.5f).var(random.nextInt(9)).var(3).done()
                        : new Pk(0x09).b(random.nextInt(9)).done());
                break;
            case 28:
                add(new Pk(0x2B).b(pick(new int[]{1, 2, 7, 8})).f(random.nextInt(3) / 2f).done());
                break;
            case 29:
                map();
                break;
            case 30:
                add(new Pk(0x25).var(200 + random.nextInt(3)).pos(x, y, z).b(random.nextInt(12)).done());
                break;
            case 31:
                blockEntity();
                break;
            case 32:
                border();
                break;
            case 33:
                body();
                break;
            default:
                add(new Pk(0x1A).i(mob).b(2).done());
                if (mob != SELF && actors.contains(mob)) { // the hit's push, which bends the view from this player
                    add(new Pk(0x12).var(mob).s(step() * 200).s(step() * 200).s(step() * 200).done());
                    if (seated.remove(mob) != null) { // gets up again
                        getUp(mob);
                    } else if (!stands.isEmpty() && random.nextBoolean()) { // sits down, which stops them
                        int seat = stands.get(random.nextInt(stands.size()));
                        if (!seated.containsValue(seat)) {
                            seated.put(mob, seat);
                            add(new Pk(0x1B).i(mob).i(seat).b(0).done());
                        }
                    }
                }
                break;
        }
    }

    // ---------------- things ----------------

    private int pick(int[] of) {
        return of[random.nextInt(of.length)];
    }

    private int step() {
        return random.nextInt(41) - 20;
    }

    private byte[] item() {
        int[] items = {267, 35, 322, 298};
        return random.nextInt(5) == 0 ? new byte[]{-1, -1}
                : RecordingFixture.itemSlot(pick(items), 1 + random.nextInt(60), 0);
    }

    private byte[] inventory() {
        Pk p = new Pk(0x30).b(0).s(45);
        for (int i = 0; i < 45; i++) {
            p.raw(item());
        }
        return p.done();
    }

    private static UUID player(int i) {
        return new UUID(77, i);
    }

    private void tab(int i) {
        add(new Pk(0x38).var(0).var(1).uuid(player(i)).str("Fake" + i).var(1).str("textures").str("none" + i).b(0)
                .var(0).var(50).b(0).done());
    }

    private void spawnPlayer(int i) {
        add(new Pk(0x0C).var(nextId).uuid(player(i)).i(Pk.at(i * 3)).i(Pk.at(4)).i(Pk.at(5)).b(step(), step()).s(0)
                .b(0x66).f(20f).b(0x7F).done());
        actors.add(nextId);
        born(true);
    }

    /** The server says where somebody stands who no longer rides. */
    private void getUp(int rider) {
        add(new Pk(0x1B).i(rider).i(-1).b(0).done());
        add(new Pk(0x18).var(rider).i(Pk.at(random.nextInt(60) - 30)).i(Pk.at(5)).i(Pk.at(3)).b(step(), step(), 1).done());
    }

    private void born(boolean alive) {
        if (alive) {
            living.add(nextId);
        }
        all.add(nextId++);
    }

    private void spawn(int x, int y, int z) {
        if (all.size() > 30) {
            return;
        }
        int kind = random.nextInt(4);
        if (kind == 0) {
            tab(random.nextInt(8));
            spawnPlayer(random.nextInt(4));
        } else if (kind == 1) {
            int type = pick(new int[]{54, 120, 60});
            add(Pk.mob(nextId, type, x, y, z));
            if (type == 54) {
                actors.add(nextId);
            }
            born(true);
        } else if (kind == 2) { // an armour stand
            add(new Pk(0x0E).var(nextId).b(78).i(Pk.at(x)).i(Pk.at(y)).i(Pk.at(z)).b(0, step()).i(0).done());
            add(new Pk(0x1C).var(nextId).b(0x82).str("Name " + nextId).b(0x63, 0, 0, 0, 1).b(0x0A, 16).b(0x7F).done());
            stands.add(nextId);
            born(true);
        } else { // an item lying on the floor nobody changes
            Pk item = new Pk(0x0E).var(nextId).b(2).i(Pk.at(42.5)).i(Pk.at(4)).i(Pk.at(z)).b(0, 0);
            if (random.nextBoolean()) {
                add(item.i(1).s(0).s(0).s(0).done());
            } else { // it hops some way, until the server says where it lies
                add(item.i(0).done());
                add(new Pk(0x12).var(nextId).s(0).s(0).s(0).done());
                add(new Pk(0x18).var(nextId).i(Pk.at(42.5)).i(Pk.at(4)).i(Pk.at(z)).b(0, 0, 1).done());
            }
            add(new Pk(0x1C).var(nextId).b(0xAA).raw(RecordingFixture.itemSlot(266, 1 + random.nextInt(4), 0)).b(0x7F)
                    .done());
            born(false);
        }
    }

    /** Now and then one fireball, which the server puts right every ten ticks, as a real one does. */
    private void fireball(int t) {
        if (t == OTHER_WORLD) {
            flightEnds = 0;
        }
        if (t < flightEnds) {
            if ((flightEnds - t) % 10 == 0) {
                add(new Pk(0x18).var(FIREBALL).i(Pk.at(random.nextInt(60) - 30)).i(Pk.at(100)).i(Pk.at(0))
                        .b(step(), 0, 0).done());
            }
        } else if (t == flightEnds && t > 0) {
            add(Pk.destroy(FIREBALL));
        } else if (random.nextInt(100) == 0) {
            add(Pk.fireball(FIREBALL, 0, 100, 0, random.nextInt(800) - 400, 100, random.nextInt(800) - 400));
            flightEnds = t + 1 + random.nextInt(130);
        }
    }

    /** A player laid in a bed the server put there, then moved. */
    private void body() {
        int at = 34 + random.nextInt(12);
        add(Pk.block(at, 14, 44, 26 << 4 | random.nextInt(4)));
        tab(0);
        int id = nextId;
        spawnPlayer(0);
        add(new Pk(0x0A).var(id).pos(at, 14, 44).done());
        add(new Pk(0x18).var(id).i(Pk.at(at)).i(Pk.at(4)).i(Pk.at(40)).b(step(), 0, 1).done());
    }

    private void title() {
        int action = random.nextInt(5);
        Pk p = new Pk(0x45).var(action);
        if (action < 2) {
            p.text("title " + random.nextInt(9));
        } else if (action == 2) {
            p.i(random.nextInt(20)).i(40 + random.nextInt(300)).i(20);
        }
        add(p.done());
    }

    private void team() {
        String name = "t" + random.nextInt(5);
        int mode = random.nextInt(5);
        Pk p = new Pk(0x3E).str(name).b(mode);
        if (mode == 0 || mode == 2) {
            p.str(name).str("p" + random.nextInt(9)).str("s").b(0).str("always").b(random.nextInt(16));
        }
        if (mode == 0 || mode >= 3) {
            p.var(2).str("Fake" + random.nextInt(8)).str("Fake" + random.nextInt(8));
        }
        add(p.done());
    }

    private void objective() {
        String name = random.nextInt(4) == 0 ? "side" : "below";
        int mode = random.nextInt(3);
        Pk p = new Pk(0x3B).str(name).b(mode);
        if (mode != 1) {
            p.str("Title " + random.nextInt(9)).str("integer");
        }
        add(p.done());
        if (random.nextBoolean()) {
            add(new Pk(0x3D).b(random.nextInt(3)).str(name).done());
        }
    }

    private void map() {
        boolean whole = random.nextInt(3) == 0;
        int columns = whole ? 128 : random.nextInt(3) * 8;
        Pk p = new Pk(0x34).var(random.nextInt(2)).b(0).var(1).b(0x10, step(), step()).b(columns);
        if (columns > 0) {
            int rows = whole ? 128 : 4;
            byte[] pixels = new byte[columns * rows];
            random.nextBytes(pixels);
            p.b(rows).b(0).b(0).var(pixels.length).raw(pixels);
        }
        add(p.done());
    }

    private void blockEntity() {
        int x = 1 + random.nextInt(3);
        int kind = random.nextInt(4);
        if (!loaded(0, 0)) {
            return;
        }
        if (kind == 0) {
            add(Pk.block(x, 5, 7, 63 << 4));
            add(new Pk(0x33).pos(x, 5, 7).text("sign " + random.nextInt(9)).text("").text("").text("").done());
        } else if (kind == 1) {
            add(Pk.block(x, 5, 9, 54 << 4 | 3));
            add(new Pk(0x24).pos(x, 5, 9).b(1, random.nextInt(2)).var(54).done());
        } else {
            add(Pk.block(x, 5, 7, pick(BLOCKS)));
        }
    }

    private void border() {
        int action = pick(new int[]{0, 2, 4, 5});
        Pk p = new Pk(0x44).var(action);
        if (action == 0) {
            p.d(100 + random.nextInt(900));
        } else if (action == 2) {
            p.d(random.nextInt(9)).d(random.nextInt(9));
        } else {
            p.var(random.nextInt(30));
        }
        add(p.done());
    }
}
