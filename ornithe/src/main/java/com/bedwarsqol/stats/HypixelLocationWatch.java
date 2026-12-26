package com.bedwarsqol.stats;

import com.bedwarsqol.feature.DiagLog;
import com.bedwarsqol.feature.FeatureTasks;
import com.bedwarsqol.feature.HypixelLocationCodec;
import com.bedwarsqol.game.GamePlace;
import com.bedwarsqol.game.PlaceTracker;
import com.bedwarsqol.mixin.NetworkManagerAccessor;
import com.bedwarsqol.ornithe.ModEvents;
import com.bedwarsqol.ornithe.ServerConnectEvent;
import com.bedwarsqol.rewind.watch.PlaybackGate;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import net.minecraft.client.Minecraft;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.network.PacketBuffer;
import net.minecraft.network.play.client.C17PacketCustomPayload;
import net.minecraft.network.play.server.S3FPacketCustomPayload;

/**
 * The one reader of the Hypixel Mod API location event. A netty handler ahead of the vanilla packet handler (the
 * pattern the official Forge Mod API mod uses) copies {@code hypixel:hello} and {@code hyevent:location}; on the
 * client thread a hello triggers our single {@code hypixel:register}, and a location is decoded, fed to the
 * {@link PlaceTracker} and posted as {@link ModEvents#LOCATION} (Height Limit listens there). The register message is
 * only ever sent after Hypixel's own hello and only on the exact Hypixel host; off Hypixel this class sends nothing.
 * {@code TeamUpgradesWatch}, {@code PartyRosterWatch} and Rewind keep their own taps.
 */
public final class HypixelLocationWatch {

    private static final String HANDLER_NAME = "cobblify_location";

    private static final PlaceTracker TRACKER = new PlaceTracker();

    private HypixelLocationWatch() {
    }

    /**
     * Where the server last said the player is, for the client's current world ({@code mc.theWorld}); never null.
     * Client thread.
     */
    public static GamePlace place() {
        return place(world());
    }

    /**
     * The place for {@code world}: {@link GamePlace#NONE} unless the last location arrived in exactly that world, so
     * a read between a world switch and the next client tick never sees the old world's place. Callers that also
     * hand the world elsewhere pass the same object here. Client thread.
     */
    public static GamePlace place(Object world) {
        return TRACKER.current(world);
    }

    public static void onServerConnect(ServerConnectEvent event) {
        if (event == null || event.manager == null) return;
        try {
            io.netty.channel.Channel channel = ((NetworkManagerAccessor) event.manager).bedwarsqol$getChannel();
            if (channel == null) return;
            if (channel.pipeline().get(HANDLER_NAME) != null) return;
            channel.pipeline().addBefore("packet_handler", HANDLER_NAME, new PacketTap());
        } catch (RuntimeException e) {
            DiagLog.log("location: pipeline hook failed " + e);
        }
    }

    /** Per client tick, with the client's world: a world change clears the place. */
    public static void onClientTick(Object world) {
        TRACKER.onTick(world);
    }

    private static Object world() {
        Minecraft mc = Minecraft.getMinecraft();
        return mc == null ? null : mc.theWorld;
    }

    private static void sendRegister() {
        Minecraft mc = Minecraft.getMinecraft();
        NetHandlerPlayClient net = mc == null ? null : mc.getNetHandler();
        if (net == null || !HypixelContext.isOnHypixel()) return;
        if (!net.getNetworkManager().isChannelOpen()) return;
        PacketBuffer buf = new PacketBuffer(Unpooled.wrappedBuffer(HypixelLocationCodec.registerPayload()));
        net.addToSendQueue(new C17PacketCustomPayload(HypixelLocationCodec.REGISTER_CHANNEL, buf));
        DiagLog.log("location: sent " + HypixelLocationCodec.REGISTER_CHANNEL);
    }

    /**
     * One copied payload, on the client thread: a hello runs {@code register} once; a location that decodes is fed
     * to the tracker for {@code world} and then posted; anything else does nothing.
     */
    static void onPayload(String channel, byte[] data, Object world, Runnable register) {
        if (HypixelLocationCodec.HELLO_CHANNEL.equals(channel)) {
            register.run();
        } else if (HypixelLocationCodec.LOCATION_CHANNEL.equals(channel)) {
            HypixelLocationCodec.Location loc = HypixelLocationCodec.decodeLocation(data);
            if (loc == null) return;
            TRACKER.onLocation(world, loc);
            ModEvents.post(ModEvents.LOCATION, loc);
        }
    }

    /** Reads (never consumes) the two payloads passing through the connection. */
    private static final class PacketTap extends ChannelInboundHandlerAdapter {
        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
            if (msg instanceof S3FPacketCustomPayload) {
                try {
                    S3FPacketCustomPayload p = (S3FPacketCustomPayload) msg;
                    final String channel = p.getChannelName();
                    if (HypixelLocationCodec.HELLO_CHANNEL.equals(channel)
                            || HypixelLocationCodec.LOCATION_CHANNEL.equals(channel)) {
                        final byte[] data = copy(p.getBufferData());
                        // The ticket of the moment the packet was read: a payload from before a Rewind
                        // recording started playing never reaches the client thread during or after it.
                        final PlaybackGate.Ticket ticket = PlaybackGate.ticket();
                        FeatureTasks.schedule(ticket,
                                () -> onPayload(channel, data, world(), HypixelLocationWatch::sendRegister));
                    }
                } catch (RuntimeException e) {
                    DiagLog.log("location: payload read failed " + e);
                }
            }
            super.channelRead(ctx, msg);
        }

        private static byte[] copy(ByteBuf buf) {
            if (buf == null) return new byte[0];
            ByteBuf view = buf.duplicate(); // own reader index; the vanilla handler still sees the whole payload
            byte[] out = new byte[view.readableBytes()];
            view.readBytes(out);
            return out;
        }
    }
}
