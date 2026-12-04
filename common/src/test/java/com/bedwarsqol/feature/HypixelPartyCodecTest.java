package com.bedwarsqol.feature;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.util.Random;
import java.util.UUID;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Byte vectors follow the HypixelDev ModAPI 1.0.3 serializer layout: {@code bool success} (else
 * {@code varint error}), {@code varint version}, {@code bool inParty}, {@code varint n}, then n x
 * (UUID as two big-endian longs, most significant first, {@code varint role}).
 */
public class HypixelPartyCodecTest {

    // High bits set on purpose so a signed-byte slip in the long assembly shows.
    private static final UUID LEADER = UUID.fromString("f7c77d99-9f15-4a66-a87d-c4a51ef30d19");
    private static final UUID MOD = UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5");
    private static final UUID MEMBER = UUID.fromString("853c80ef-3c37-49fd-aa49-938b674adae6");

    private static void uuid(ByteArrayOutputStream out, UUID id) {
        long[] halves = {id.getMostSignificantBits(), id.getLeastSignificantBits()};
        for (long v : halves) {
            for (int shift = 56; shift >= 0; shift -= 8) out.write((int) (v >>> shift) & 0xFF);
        }
    }

    private static ByteArrayOutputStream okHeader(int version, boolean inParty) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(1);                                   // success
        HypixelLocationCodec.writeVarInt(out, version);
        out.write(inParty ? 1 : 0);
        return out;
    }

    private static byte[] party(int count, Object... uuidRolePairs) {
        ByteArrayOutputStream out = okHeader(2, true);
        HypixelLocationCodec.writeVarInt(out, count);
        for (int i = 0; i < uuidRolePairs.length; i += 2) {
            uuid(out, (UUID) uuidRolePairs[i]);
            HypixelLocationCodec.writeVarInt(out, (Integer) uuidRolePairs[i + 1]);
        }
        return out.toByteArray();
    }

    @Test
    public void requestPayloadIsVarIntTwo() {
        assertArrayEquals(new byte[]{0x02}, HypixelPartyCodec.requestPayload());
        assertEquals("hypixel:party_info", HypixelPartyCodec.CHANNEL);
    }

    @Test
    public void decodesV2PartyWithAllThreeRolesInReplyOrder() {
        HypixelPartyCodec.Reply r = HypixelPartyCodec.decode(party(3, MEMBER, 2, LEADER, 0, MOD, 1));
        assertNotNull(r);
        assertTrue(r.success);
        assertTrue(r.inParty);
        assertEquals(3, r.members.size());
        assertEquals(MEMBER, r.members.get(0).uuid);
        assertEquals(HypixelPartyCodec.Role.MEMBER, r.members.get(0).role);
        assertEquals(LEADER, r.members.get(1).uuid);
        assertEquals(HypixelPartyCodec.Role.LEADER, r.members.get(1).role);
        assertEquals(MOD, r.members.get(2).uuid);
        assertEquals(HypixelPartyCodec.Role.MOD, r.members.get(2).role);
    }

    @Test
    public void decodesNotInParty() {
        HypixelPartyCodec.Reply r = HypixelPartyCodec.decode(new byte[]{1, 2, 0});
        assertNotNull(r);
        assertTrue(r.success);
        assertFalse(r.inParty);
        assertTrue(r.members.isEmpty());
    }

    @Test
    public void decodesEveryBuiltinErrorIdAndAnUnknownOne() {
        int[] ids = {HypixelPartyCodec.ERROR_DISABLED, HypixelPartyCodec.ERROR_INTERNAL_SERVER_ERROR,
                HypixelPartyCodec.ERROR_RATE_LIMITED, HypixelPartyCodec.ERROR_INVALID_PACKET_VERSION,
                HypixelPartyCodec.ERROR_NO_LONGER_SUPPORTED, 9};
        assertArrayEquals(new int[]{1, 2, 3, 4, 5, 9}, ids);
        for (int id : ids) {
            HypixelPartyCodec.Reply r = HypixelPartyCodec.decode(new byte[]{0, (byte) id});
            assertNotNull("id " + id, r);
            assertFalse(r.success);
            assertEquals(id, r.errorId);
            assertFalse(r.inParty);
            assertTrue(r.members.isEmpty());
        }
        // A multi-byte varint id still decodes.
        HypixelPartyCodec.Reply big = HypixelPartyCodec.decode(new byte[]{0, (byte) 0xAC, 0x02});
        assertEquals(300, big.errorId);
    }

    @Test
    public void rejectsOtherVersions() {
        // v1 layout: bool hasLeader, leader UUID, varint n, n UUIDs
        ByteArrayOutputStream v1 = okHeader(1, true);
        uuid(v1, LEADER);
        HypixelLocationCodec.writeVarInt(v1, 0);
        assertNull(HypixelPartyCodec.decode(v1.toByteArray()));
        assertNull(HypixelPartyCodec.decode(new byte[]{1, 1, 0}));
        assertNull(HypixelPartyCodec.decode(new byte[]{1, 3, 0}));
    }

    @Test
    public void rejectsRoleOutsideZeroToTwo() {
        assertNull(HypixelPartyCodec.decode(party(2, LEADER, 0, MEMBER, 3)));
        assertNull(HypixelPartyCodec.decode(party(1, LEADER, 127)));
    }

    @Test
    public void rejectsTruncatedAndEmptyFrames() {
        byte[] whole = party(2, LEADER, 0, MEMBER, 2);
        for (int len = 0; len < whole.length; len++) {
            byte[] cut = new byte[len];
            System.arraycopy(whole, 0, cut, 0, len);
            assertNull("cut at " + len, HypixelPartyCodec.decode(cut));
        }
        assertNotNull(HypixelPartyCodec.decode(whole));
        assertNull(HypixelPartyCodec.decode(new byte[]{0}));        // error frame without an id
        assertNull(HypixelPartyCodec.decode(null));
    }

    @Test
    public void rejectsOversizeAndNegativeCounts() {
        Object[] pairs = new Object[202];
        for (int i = 0; i < 101; i++) {
            pairs[2 * i] = new UUID(i, i);
            pairs[2 * i + 1] = 2;
        }
        assertNull(HypixelPartyCodec.decode(party(101, pairs)));    // all 101 members present, still too many

        Object[] hundred = new Object[200];
        System.arraycopy(pairs, 0, hundred, 0, 200);
        HypixelPartyCodec.Reply max = HypixelPartyCodec.decode(party(100, hundred));
        assertNotNull(max);
        assertEquals(100, max.members.size());

        // varint -1 (five bytes)
        assertNull(HypixelPartyCodec.decode(new byte[]{1, 2, 1, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF,
                (byte) 0xFF, 0x0F}));
    }

    @Test
    public void membersAreImmutable() {
        HypixelPartyCodec.Reply r = HypixelPartyCodec.decode(party(1, LEADER, 0));
        try {
            r.members.clear();
            throw new AssertionError("members list was mutable");
        } catch (UnsupportedOperationException expected) {
            // ok
        }
    }

    @Test
    public void neverThrowsOnRandomBytes() {
        Random rnd = new Random(42);
        for (int i = 0; i < 20000; i++) {
            byte[] b = new byte[rnd.nextInt(60)];
            rnd.nextBytes(b);
            if (b.length > 0 && rnd.nextBoolean()) b[0] = 1;
            if (b.length > 1 && rnd.nextBoolean()) b[1] = 2;
            HypixelPartyCodec.decode(b);                            // must not throw
        }
    }
}
