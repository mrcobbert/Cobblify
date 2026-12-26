package com.bedwarsqol.rewind.watch;

import com.bedwarsqol.rewind.RewindFormat;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** Writes one well-formed protocol-47 packet for a test recording. */
final class Pk {

    private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    private final DataOutputStream out = new DataOutputStream(bytes);

    Pk(int id) {
        var(id);
    }

    private interface Write {
        void run() throws IOException;
    }

    private Pk put(Write w) {
        try {
            w.run();
        } catch (IOException e) {
            throw new AssertionError(e);
        }
        return this;
    }

    Pk var(int v) {
        byte[] b = new byte[5];
        int n = RewindFormat.putVarInt(b, 0, v);
        return put(() -> out.write(b, 0, n));
    }

    Pk b(int... values) {
        return put(() -> {
            for (int v : values) {
                out.writeByte(v);
            }
        });
    }

    Pk s(int v) {
        return put(() -> out.writeShort(v));
    }

    Pk i(int v) {
        return put(() -> out.writeInt(v));
    }

    Pk l(long v) {
        return put(() -> out.writeLong(v));
    }

    Pk f(float v) {
        return put(() -> out.writeFloat(v));
    }

    Pk d(double v) {
        return put(() -> out.writeDouble(v));
    }

    Pk raw(byte[] v) {
        return put(() -> out.write(v));
    }

    Pk str(String v) {
        byte[] b = v.getBytes(StandardCharsets.UTF_8);
        return var(b.length).raw(b);
    }

    Pk text(String v) {
        return str("{\"text\":\"" + v + "\"}");
    }

    Pk uuid(UUID v) {
        return l(v.getMostSignificantBits()).l(v.getLeastSignificantBits());
    }

    Pk pos(int x, int y, int z) {
        return l((x & 0x3FFFFFFL) << 38 | (y & 0xFFFL) << 26 | z & 0x3FFFFFFL);
    }

    byte[] done() {
        return bytes.toByteArray();
    }

    // ---------------- packets several tests use ----------------

    static byte[] time(long total, long day) {
        return new Pk(0x03).l(total).l(day).done();
    }

    static byte[] chat(String line) {
        return new Pk(0x02).text(line).b(0).done();
    }

    /** A whole chunk whose lowest {@code sections} sections have {@code state} in their lowest four layers. */
    static byte[] chunk(int x, int z, int sections, int state, boolean sky) {
        byte[] data = sections(sections, state, sky);
        return new Pk(0x21).i(x).i(z).b(1).s((1 << sections) - 1).var(data.length).raw(data).done();
    }

    /** The same as part of a join's bulk packet, the only one that can load a chunk with no section at all. */
    static byte[] bulk(int x, int z, int sections, int state, boolean sky) {
        return new Pk(0x26).b(sky ? 1 : 0).var(1).i(x).i(z).s((1 << sections) - 1).raw(sections(sections, state, sky))
                .done();
    }

    private static byte[] sections(int sections, int state, boolean sky) {
        int size = sections * (8192 + 2048 + (sky ? 2048 : 0)) + 256;
        byte[] data = new byte[size];
        for (int s = 0; s < sections; s++) {
            for (int i = 0; i < 4 * 256; i++) {
                data[s * 8192 + 2 * i] = (byte) state;
                data[s * 8192 + 2 * i + 1] = (byte) (state >> 8);
            }
        }
        if (sky) {
            java.util.Arrays.fill(data, sections * (8192 + 2048), sections * (8192 + 4096), (byte) 0xFF);
        }
        return data;
    }

    static byte[] unload(int x, int z) {
        return new Pk(0x21).i(x).i(z).b(1).s(0).var(0).done();
    }

    static byte[] block(int x, int y, int z, int state) {
        return new Pk(0x23).pos(x, y, z).var(state).done();
    }

    static byte[] mob(int id, int type, double x, double y, double z) {
        return new Pk(0x0F).var(id).b(type).i(at(x)).i(at(y)).i(at(z)).b(0, 0, 0).s(0).s(0).s(0)
                .b(0x66).f(20f).b(0x7F).done();
    }

    /** A fireball someone threw: the client keeps pushing it the way {@code sx, sy, sz} point. */
    static byte[] fireball(int id, double x, double y, double z, int sx, int sy, int sz) {
        return new Pk(0x0E).var(id).b(63).i(at(x)).i(at(y)).i(at(z)).b(0, 0).i(42).s(sx).s(sy).s(sz).done();
    }

    static byte[] destroy(int... ids) {
        Pk p = new Pk(0x13).var(ids.length);
        for (int id : ids) {
            p.var(id);
        }
        return p.done();
    }

    static byte[] effect(int entity, int effect, int amplifier, int duration) {
        return new Pk(0x1D).var(entity).b(effect, amplifier).var(duration).b(0).done();
    }

    static int at(double v) {
        return (int) Math.floor(v * 32);
    }
}
