package com.bedwarsqol.feature;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * Wire format of the Hypixel Mod API {@code hypixel:party_info} plugin message, version 2. Pure byte
 * codec (no Minecraft types); the platform adapter wraps it in C17/S3F custom-payload packets.
 *
 * <p>Protocol (github.com/HypixelDev/ModAPI 1.0.3, {@code ServerboundPartyInfoPacket},
 * {@code ClientboundPartyInfoPacket}, {@code PacketSerializer}, {@code BuiltinErrorReason}):
 * <ul>
 *   <li>Request: {@code varint version=2}, nothing else.</li>
 *   <li>Reply: {@code bool success}. When false, a {@code varint} error id follows and nothing else.
 *       When true: {@code varint version}, {@code bool inParty}, and when in a party {@code varint n}
 *       then n members, each a UUID as two big-endian longs (most significant first) and a
 *       {@code varint} role (0 leader, 1 mod, 2 member).</li>
 * </ul>
 *
 * <p>Replies carry no request id, so a reply another mod asked for decodes the same as ours.
 */
public final class HypixelPartyCodec {

    public static final String CHANNEL = "hypixel:party_info";

    public static final int ERROR_DISABLED = 1;
    public static final int ERROR_INTERNAL_SERVER_ERROR = 2;
    public static final int ERROR_RATE_LIMITED = 3;
    public static final int ERROR_INVALID_PACKET_VERSION = 4;
    public static final int ERROR_NO_LONGER_SUPPORTED = 5;

    private static final int VERSION = 2;
    private static final int MAX_MEMBERS = 100;

    private HypixelPartyCodec() {
    }

    /** Party role, in the ModAPI's id order. */
    public enum Role {
        LEADER, MOD, MEMBER;

        private static final Role[] BY_ID = values();

        static Role byId(int id) {
            return id >= 0 && id < BY_ID.length ? BY_ID[id] : null;
        }
    }

    /** One party member: the account UUID and its role. */
    public static final class Member {
        public final UUID uuid;
        public final Role role;

        public Member(UUID uuid, Role role) {
            this.uuid = uuid;
            this.role = role;
        }
    }

    /**
     * A decoded reply. {@link #success} false means an error frame carrying {@link #errorId}; then
     * {@link #inParty} is false and {@link #members} empty. Members keep reply order.
     */
    public static final class Reply {
        public final boolean success;
        public final int errorId;
        public final boolean inParty;
        public final List<Member> members;

        private Reply(boolean success, int errorId, boolean inParty, List<Member> members) {
            this.success = success;
            this.errorId = errorId;
            this.inParty = inParty;
            this.members = members;
        }

        public static Reply ok(boolean inParty, List<Member> members) {
            List<Member> copy = inParty && members != null
                    ? Collections.unmodifiableList(new ArrayList<>(members))
                    : Collections.<Member>emptyList();
            return new Reply(true, 0, inParty, copy);
        }

        public static Reply error(int errorId) {
            return new Reply(false, errorId, false, Collections.<Member>emptyList());
        }
    }

    /** Payload of the {@code hypixel:party_info} request: {@code varint 2}. */
    public static byte[] requestPayload() {
        return new byte[]{VERSION};
    }

    /**
     * Decode a {@code hypixel:party_info} reply. {@code null} for a version other than 2, a role id
     * outside 0-2, a negative or oversize (more than 100) member count, or malformed bytes; never
     * throws. Bytes after a complete frame are ignored, as the ModAPI does.
     */
    public static Reply decode(byte[] data) {
        if (data == null) return null;
        try {
            HypixelLocationCodec.Reader r = new HypixelLocationCodec.Reader(data);
            if (!r.bool()) return Reply.error(r.varInt());
            if (r.varInt() != VERSION) return null;
            if (!r.bool()) return Reply.ok(false, null);
            int count = r.varInt();
            if (count < 0 || count > MAX_MEMBERS) return null;
            List<Member> members = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                UUID id = new UUID(readLong(r), readLong(r));
                Role role = Role.byId(r.varInt());
                if (role == null) return null;
                members.add(new Member(id, role));
            }
            return Reply.ok(true, members);
        } catch (RuntimeException malformed) {
            return null;
        }
    }

    /** One big-endian long from the reader's next eight bytes. */
    private static long readLong(HypixelLocationCodec.Reader r) {
        long v = 0;
        for (int i = 0; i < 8; i++) v = (v << 8) | r.byteAt();
        return v;
    }
}
