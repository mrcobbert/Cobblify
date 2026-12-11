package com.bedwarsqol.feature.practice;

import com.bedwarsqol.BedwarsQol;
import com.bedwarsqol.config.ClientSettings;
import com.bedwarsqol.feature.PracticeRules;
import com.bedwarsqol.mixin.EntityTrackerAccessor;
import net.minecraft.entity.EntityTrackerEntry;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.network.play.server.S19PacketEntityHeadLook;
import net.minecraft.network.play.server.S38PacketPlayerListItem;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.integrated.IntegratedServer;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.BlockPos;
import net.minecraft.util.MathHelper;
import net.minecraft.util.MovingObjectPosition;
import net.minecraft.util.Vec3;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The one Practice dummy's lifecycle, on the integrated server thread only: place, move and remove it for the
 * Practice key, and remove it as soon as it must not exist. It exists only while Practice is on, for the world's
 * owner, alive, in the dummy's dimension, on the server that made it, with the world not open to LAN (a LAN
 * guest's client has no tab entry for it and could not show it).
 *
 * <p>The dummy is never in the server's player list ({@code playerLoggedIn} is never called): it is not saved,
 * not counted and gets no chunks. Its owner gets its tab entry before its spawn, and the entry's removal with it.
 */
public final class PracticeDummies {

    /** How far the Practice key reaches, blocks from the eye. */
    static final double REACH = 6.0;

    private static volatile PracticeDummy dummy;
    private static EntityPlayerMP owner;
    private static MinecraftServer server;
    /** True while the owner's client had the dummy's entity at the owner's last tick. */
    private static boolean ownerSaw;

    /** The latest Practice key press not yet handled: {server, owner id, eye, look}; the server tick takes it. */
    private static final AtomicReference<Object[]> PRESS = new AtomicReference<Object[]>();

    private PracticeDummies() {
    }

    /** The dummy that exists now, or null (any thread may read it; only the server thread changes it). */
    public static EntityPlayerMP current() {
        return dummy;
    }

    /** True when {@code player} may have a dummy: the owner of a running integrated server, alive, Practice on. */
    private static boolean allowed(MinecraftServer srv, EntityPlayerMP player) {
        ClientSettings c = BedwarsQol.config;
        if (c == null || !c.clutchPractice) return false;
        if (!(srv instanceof IntegratedServer) || ((IntegratedServer) srv).getPublic()) return false;
        if (player == null || player.isDead || player.getHealth() <= 0) return false;
        if (!player.getName().equals(srv.getServerOwner())) return false;
        return srv.getConfigurationManager().getPlayerByUUID(player.getUniqueID()) == player;
    }

    /** True while the current dummy may stay; false also when its server is gone. */
    private static boolean keep(PracticeDummy d) {
        MinecraftServer srv = MinecraftServer.getServer();
        return d != null && !d.isDead && srv == server && allowed(srv, owner) && owner.dimension == d.dimension
                && srv.worldServerForDimension(d.dimension) == d.worldObj
                // Still in its world: an unloaded chunk drops its entities without marking them dead.
                && d.worldObj.getEntityByID(d.getEntityId()) == d;
    }

    /**
     * Any server-side player's tick (from the Practice player hook, before its own checks): removes the dummy as
     * soon as it must not exist.
     */
    public static void onPlayerTick(EntityPlayer player) {
        Object[] press = PRESS.getAndSet(null);
        // A press made for a server that has since closed is dropped, never replayed in the next world.
        if (press != null && press[0] == MinecraftServer.getServer()) onKey((UUID) press[1], (Vec3) press[2], (Vec3) press[3]);
        PracticeDummy d = dummy;
        if (d == null || player == d || !(player instanceof EntityPlayerMP)) return;
        if (!keep(d)) {
            remove();
            return;
        }
        if (player != owner) return;
        // The owner ticks even where the dummy does not (its chunks not loaded around it), so a client that is sent
        // the dummy again is always told its head yaw.
        boolean sees = ownerSees(d);
        if (sees && !ownerSaw) sendHeadLook(d);
        ownerSaw = sees;
    }

    /** The dummy's own tick, first: false when it was removed (or is a leftover) and must not tick on. */
    static boolean onDummyTick(PracticeDummy d) {
        if (d != dummy) {
            d.setDead();
            return false;
        }
        if (keep(d)) return true;
        remove();
        return false;
    }

    /** Removes the dummy: from its world (every viewer drops the entity), then the owner's tab entry. */
    static void remove() {
        PracticeDummy d = dummy;
        EntityPlayerMP o = owner;
        MinecraftServer srv = server;
        dummy = null;
        owner = null;
        server = null;
        ownerSaw = false;
        if (d == null || srv != MinecraftServer.getServer()) return; // a closed server: nothing left to tell
        d.worldObj.removeEntity(d);
        EntityPlayerMP to = srv.getConfigurationManager().getPlayerByUUID(o.getUniqueID());
        if (to == null) to = o;
        to.playerNetServerHandler.sendPacket(new S38PacketPlayerListItem(S38PacketPlayerListItem.Action.REMOVE_PLAYER, d));
    }

    /**
     * The Practice key, from the client thread: leaves the press for {@code srv}'s next player tick. No task is
     * queued on either thread, so nothing of it outlives the server it was made for.
     */
    static void press(MinecraftServer srv, UUID ownerId, Vec3 eye, Vec3 look) {
        PRESS.set(new Object[]{srv, ownerId, eye, look});
    }

    /**
     * The Practice key, on the server thread, with the owner's eye and look as its client saw them: remove the dummy
     * when aimed at, otherwise place it on (or move it to) the aimed block within {@link #REACH}; nothing when the
     * dummy may not exist or nothing is aimed at.
     */
    static void onKey(UUID ownerId, Vec3 eye, Vec3 look) {
        MinecraftServer srv = MinecraftServer.getServer();
        if (srv == null) return;
        EntityPlayerMP player = srv.getConfigurationManager().getPlayerByUUID(ownerId);
        if (!allowed(srv, player)) return;
        if (dummy != null && !keep(dummy)) remove();
        World world = player.worldObj;
        Vec3 end = eye.addVector(look.xCoord * REACH, look.yCoord * REACH, look.zCoord * REACH);
        MovingObjectPosition block = world.rayTraceBlocks(eye, end, false, true, false);
        if (block != null && block.typeOfHit != MovingObjectPosition.MovingObjectType.BLOCK) block = null;
        double blockDistance = block == null ? Double.MAX_VALUE : eye.distanceTo(block.hitVec);
        PracticeDummy d = dummy;
        boolean aimsAtDummy = false;
        if (d != null) {
            double border = d.getCollisionBorderSize();
            AxisAlignedBB box = d.getEntityBoundingBox().expand(border, border, border);
            MovingObjectPosition hit = box.calculateIntercept(eye, end);
            double distance = box.isVecInside(eye) ? 0 : hit == null ? Double.MAX_VALUE : eye.distanceTo(hit.hitVec);
            aimsAtDummy = distance < Double.MAX_VALUE && distance <= blockDistance;
        }
        switch (PracticeRules.keyAction(true, d != null, aimsAtDummy, block != null)) {
            case REMOVE:
                remove();
                return;
            case PLACE:
            case MOVE:
                double[] spot = spot(world, block);
                if (spot == null) return;
                float yaw = PracticeRules.facingYaw(player.posX - spot[0], player.posZ - spot[2]);
                if (d == null) {
                    place(srv, player, spot, yaw);
                } else {
                    d.forgetHome();
                    d.setLocationAndAngles(spot[0], spot[1], spot[2], yaw, 0f);
                    d.rotationYawHead = yaw;
                }
                return;
            default:
        }
    }

    private static void place(MinecraftServer srv, EntityPlayerMP player, double[] spot, float yaw) {
        WorldServer world = (WorldServer) player.worldObj;
        PracticeDummy d = new PracticeDummy(srv, world);
        d.setLocationAndAngles(spot[0], spot[1], spot[2], yaw, 0f);
        d.rotationYawHead = yaw;
        d.forgetHome();
        // The client builds another player's entity from its tab entry, so the entry goes first.
        player.playerNetServerHandler.sendPacket(new S38PacketPlayerListItem(S38PacketPlayerListItem.Action.ADD_PLAYER, d));
        dummy = d;
        owner = player;
        server = srv;
        ownerSaw = false;
        // The tracker sends the owner its spawn now; the rest of this owner tick (onPlayerTick) sends its head yaw.
        world.spawnEntityInWorld(d);
    }

    /**
     * Where the dummy stands for an aimed block: on its top centre when a player's box fits there, else in the cell
     * on the aimed face; null when neither fits.
     */
    private static double[] spot(World world, MovingObjectPosition block) {
        BlockPos pos = block.getBlockPos();
        double[] top = {pos.getX() + 0.5, pos.getY() + 1, pos.getZ() + 0.5};
        if (fits(world, top)) return top;
        BlockPos cell = pos.offset(block.sideHit);
        double[] face = {cell.getX() + 0.5, cell.getY(), cell.getZ() + 0.5};
        return fits(world, face) && landsBelow(world, face[0], face[1], face[2]) ? face : null;
    }

    /**
     * True when something solid lies under a dummy whose feet are at {@code x, feetY, z}: it will land there instead
     * of falling out of the world. Its whole box counts, and only blocks that stop a player (a sign does not).
     */
    static boolean landsBelow(World world, double x, double feetY, double z) {
        if (feetY <= 0) return false;
        return !world.getCollisionBoxes(new AxisAlignedBB(x - 0.3, 0, z - 0.3, x + 0.3, Math.min(feetY, 256), z + 0.3))
                .isEmpty();
    }

    private static boolean fits(World world, double[] feet) {
        AxisAlignedBB box = new AxisAlignedBB(feet[0] - 0.3, feet[1], feet[2] - 0.3, feet[0] + 0.3, feet[1] + 1.8,
                feet[2] + 0.3);
        return world.getCollisionBoxes(box).isEmpty();
    }

    /** True while the owner's client has the dummy's entity (the server's tracker sent it and has not taken it back). */
    private static boolean ownerSees(PracticeDummy d) {
        EntityPlayerMP o = owner;
        if (o == null || !(d.worldObj instanceof WorldServer)) return false;
        EntityTrackerEntry entry = ((EntityTrackerAccessor) ((WorldServer) d.worldObj).getEntityTracker())
                .bedwarsqol$entries().lookup(d.getEntityId());
        return entry != null && entry.trackingPlayers.contains(o);
    }

    /**
     * Tells the owner's client the dummy's head yaw. A player's spawn packet carries none and the tracker reports
     * only later changes, so a client that has just been sent the dummy would keep the random head yaw every new
     * living entity starts with.
     */
    private static void sendHeadLook(PracticeDummy d) {
        EntityPlayerMP o = owner;
        if (o == null) return;
        o.playerNetServerHandler.sendPacket(
                new S19PacketEntityHeadLook(d, (byte) MathHelper.floor_float(d.rotationYawHead * 256.0F / 360.0F)));
    }

    /** Back on its spot after a combo or a void fall: still, facing its owner. */
    static void returnHome(PracticeDummy d) {
        EntityPlayerMP o = owner;
        float yaw = o == null ? d.rotationYaw : PracticeRules.facingYaw(o.posX - d.homeX, o.posZ - d.homeZ);
        d.motionX = d.motionZ = 0;
        d.motionY = PracticeDummy.RESTING_MOTION_Y;
        d.fallDistance = 0;
        d.shadowY = PracticeRules.GROUND_SHADOW_Y;
        d.setLocationAndAngles(d.homeX, d.homeY, d.homeZ, yaw, 0f);
        d.rotationYawHead = yaw;
    }
}
