package com.bedwarsqol.feature;

import com.bedwarsqol.config.ClientSettings;
import com.bedwarsqol.mixin.NetworkManagerAccessor;
import com.bedwarsqol.rewind.watch.PlaybackGate;
import com.bedwarsqol.stats.HypixelContext;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import net.minecraft.client.Minecraft;
import net.minecraft.init.Blocks;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import net.minecraft.network.play.client.C08PacketPlayerBlockPlacement;
import net.minecraft.util.BlockPos;
import net.minecraft.util.EnumChatFormatting;
import net.minecraft.util.EnumFacing;
import com.bedwarsqol.ornithe.ChatReceivedEvent;
import com.bedwarsqol.ornithe.ServerConnectEvent;

/**
 * Ornithe adapter for {@link HeightLimitCore}. A netty handler ahead of the vanilla packet handler
 * sees every block placement request: each C08 becomes a placement attempt the core settles a
 * moment later against the world. The Hypixel location event, read and registered for by
 * {@code stats.HypixelLocationWatch}, arrives through {@link com.bedwarsqol.ornithe.ModEvents#LOCATION}
 * and names the map. Chat supplies Hypixel's "Build height limit reached!" verdict and the tick
 * drives world-change expiry and the sidebar {@code Map:} fallback. Everything reaches the core on
 * the client thread. This class sends nothing.
 */
public final class HeightLimitWatch {

    private static final String HANDLER_NAME = "cobblify_height_limit";
    private static final int SIDEBAR_INTERVAL = 10;

    private static final HeightLimitCore CORE = new HeightLimitCore(
            HeightLimitStore.load(HeightLimitStore.defaultFile()),
            learned -> HeightLimitStore.save(HeightLimitStore.defaultFile(), learned));

    private int ticks;

    /** The live state; read on the client thread by the HUD and the command. */
    public static HeightLimitCore core() {
        return CORE;
    }

    public void onServerConnect(ServerConnectEvent event) {
        if (event == null || event.manager == null) return;
        try {
            io.netty.channel.Channel channel = ((NetworkManagerAccessor) event.manager).bedwarsqol$getChannel();
            if (channel == null) return;
            if (channel.pipeline().get(HANDLER_NAME) != null) return;
            channel.pipeline().addBefore("packet_handler", HANDLER_NAME, new PacketTap());
        } catch (RuntimeException e) {
            DiagLog.log("heightlimit: pipeline hook failed " + e);
        }
    }

    public void onChat(ChatReceivedEvent event) {
        if (event == null || event.message == null) return;
        if (!HypixelContext.isOnHypixel()) return;
        String plain = EnumChatFormatting.getTextWithoutFormattingCodes(event.message.getUnformattedText());
        if (!HeightLimitCore.isLimitMessage(plain)) return;
        CORE.onHeightLimitMessage(System.currentTimeMillis());
        DiagLog.log("heightlimit: denied " + CORE.describe());
    }

    public void onClientTick() {
        final Minecraft mc = Minecraft.getMinecraft();
        Object world = mc == null ? null : mc.theWorld;
        boolean inGame = world != null && HypixelContext.isInActiveBedwarsGame();
        if (++ticks >= SIDEBAR_INTERVAL) {
            ticks = 0;
            if (world != null && HypixelContext.isInBedwars()) {
                String map = HypixelContext.sidebarMapLabel();
                if (map != null) CORE.onSidebarMap(world, map);
            }
        }
        CORE.onTick(System.currentTimeMillis(), world, inGame, world == null ? null : (x, y, z) -> {
            if (mc.theWorld == null) return false;
            return mc.theWorld.getBlockState(new BlockPos(x, y, z)).getBlock() != Blocks.air;
        });
    }

    /** Whether the box is currently allowed to draw: enabled and In Game Only honoured, on any server. Unknown values read "?". */
    public static boolean visible(ClientSettings cfg, boolean example) {
        if (cfg == null || !cfg.heightLimitEnabled) return false;
        if (example) return true;
        return !cfg.heightLimitInGameOnly || HypixelContext.isInActiveBedwarsGame();
    }

    /** A decoded location event from {@link com.bedwarsqol.ornithe.ModEvents#LOCATION}, client thread. */
    public void onLocation(HypixelLocationCodec.Location loc) {
        if (loc == null) return;
        Minecraft mc = Minecraft.getMinecraft();
        CORE.onLocation(mc == null ? null : mc.theWorld, loc.mode, loc.map);
        DiagLog.log("heightlimit: " + loc + " -> " + CORE.describe());
    }

    // ----- netty tap -----

    private static void onPlacement(C08PacketPlayerBlockPlacement packet) {
        if (packet.getPlacedBlockDirection() == 255) return; // "use item" in the air
        ItemStack stack = packet.getStack();
        if (stack == null || !(stack.getItem() instanceof ItemBlock)) return;
        BlockPos pos = packet.getPosition();
        if (pos == null || pos.getY() < 0) return;
        EnumFacing face = EnumFacing.getFront(packet.getPlacedBlockDirection());
        BlockPos target = pos.offset(face);
        CORE.onPlaceAttempt(target.getX(), target.getY(), target.getZ(), System.currentTimeMillis());
    }

    /** Reads (never consumes) the placements passing through the connection. */
    private static final class PacketTap extends ChannelDuplexHandler {
        @Override
        public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) throws Exception {
            if (msg instanceof C08PacketPlayerBlockPlacement) {
                final C08PacketPlayerBlockPlacement p = (C08PacketPlayerBlockPlacement) msg;
                final PlaybackGate.Ticket ticket = PlaybackGate.ticket(); // when the placement was sent
                FeatureTasks.schedule(ticket, () -> onPlacement(p));
            }
            super.write(ctx, msg, promise);
        }
    }
}
