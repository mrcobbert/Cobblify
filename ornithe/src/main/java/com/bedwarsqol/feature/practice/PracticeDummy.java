package com.bedwarsqol.feature.practice;

import com.bedwarsqol.feature.ClutchRules;
import com.bedwarsqol.feature.PracticeRules;
import com.bedwarsqol.mixin.EntityPlayerMPAccessor;
import com.mojang.authlib.GameProfile;
import net.minecraft.enchantment.EnchantmentHelper;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.ContainerPlayer;
import net.minecraft.item.ItemStack;
import net.minecraft.network.EnumPacketDirection;
import net.minecraft.network.NetHandlerPlayServer;
import net.minecraft.network.NetworkManager;
import net.minecraft.network.Packet;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.management.ItemInWorldManager;
import net.minecraft.util.BlockPos;
import net.minecraft.util.DamageSource;
import net.minecraft.util.MathHelper;
import net.minecraft.world.WorldServer;
import net.minecraft.world.WorldSettings;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * The Practice dummy: a server-side player with no client, pure AFK, that never dies. Its owner's client sees it
 * as another player ({@code EntityOtherPlayerMP}). Only {@link PracticeDummies} creates, moves and removes it, on
 * the integrated server thread; it never joins the server's player list, so it is never saved or counted.
 *
 * <p>A melee hit by a player reaches a real player's client as one velocity packet, and vanilla then puts the
 * victim's server-side motion back (the client would move it). The dummy has no client, so it keeps the hit as a
 * pending knock, {@link PracticeRules#meleeKnockback Hypixel's}, and sets it on its next tick, then runs the physics
 * a real player's movement packets would drive. Every other push (arrows, TNT, the Practice fireball) keeps its
 * vanilla motion change.
 */
public final class PracticeDummy extends EntityPlayerMP {

    /** One dummy at a time, so one fixed identity: its tab entry and its entity share it. */
    public static final UUID ID = UUID.nameUUIDFromBytes("Cobblify Practice Dummy".getBytes(StandardCharsets.UTF_8));
    public static final String NAME = "Dummy";
    /**
     * Vanilla's motion Y for a player standing still ({@code (0 - 0.08) * 0.98}), so the next tick's move touches the
     * ground and it counts as on the ground at once (with no motion it would read as airborne for a tick).
     */
    static final double RESTING_MOTION_Y = PracticeRules.GROUND_SHADOW_Y;

    /** The motion Y a 1.8 server would keep for a real player here; a melee hit's lift reads it. */
    double shadowY = PracticeRules.GROUND_SHADOW_Y;
    /** Set by a melee hit, applied (and cleared) at the start of the next tick. */
    double[] pendingKnock;
    /** The motion the pending hit found (vanilla puts it back after the hit). */
    private final double[] pendingFrom = new double[3];
    int ticksSinceHit = PracticeRules.RETURN_DELAY_TICKS;
    int groundedTicks;
    boolean hasHome;
    double homeX, homeY, homeZ;
    /** True while a hit's {@code knockBack} ran inside {@link #attackEntityFrom}: a hit that is not knockback-free. */
    private boolean knocked;

    PracticeDummy(MinecraftServer server, WorldServer world) {
        super(server, world, new GameProfile(ID, NAME), new ItemInWorldManager(world));
        new NoConnection(server, this);
        theItemInWorldManager.setGameType(WorldSettings.GameType.SURVIVAL);
        ((EntityPlayerMPAccessor) (Object) this).bedwarsqol$setRespawnInvulnerabilityTicks(0);
        inventory = new NothingFits(this);
        inventoryContainer = new ContainerPlayer(inventory, true, this);
        openContainer = inventoryContainer;
        xpCooldown = 20;
    }

    /** A connection to nowhere: every packet the server addresses to the dummy is dropped. */
    private static final class NoConnection extends NetHandlerPlayServer {
        NoConnection(MinecraftServer server, EntityPlayerMP player) {
            super(server, new NetworkManager(EnumPacketDirection.SERVERBOUND), player);
        }

        @Override
        public void sendPacket(Packet packet) {
        }
    }

    /** No pickups: items, arrows stuck in the ground. */
    private static final class NothingFits extends InventoryPlayer {
        NothingFits(EntityPlayer player) {
            super(player);
        }

        @Override
        public boolean addItemStackToInventory(ItemStack stack) {
            return false;
        }
    }

    /** Placed or moved: it walks back to wherever it first rests from now on. */
    void forgetHome() {
        hasHome = false;
        groundedTicks = 0;
        pendingKnock = null;
        shadowY = PracticeRules.GROUND_SHADOW_Y;
        ticksSinceHit = PracticeRules.RETURN_DELAY_TICKS;
        motionX = motionZ = 0;
        motionY = RESTING_MOTION_Y;
        fallDistance = 0;
    }

    @Override
    public void onUpdate() {
        if (!PracticeDummies.onDummyTick(this)) return;
        if (pendingKnock != null) {
            // The knock replaces the motion the hit found; whatever pushed the dummy after the hit and before this
            // tick (an explosion later in the same tick) stays on top of it.
            motionX = pendingKnock[0] + (motionX - pendingFrom[0]);
            motionY = pendingKnock[1] + (motionY - pendingFrom[1]);
            motionZ = pendingKnock[2] + (motionZ - pendingFrom[2]);
            pendingKnock = null;
        }
        if (ticksSinceHit < Integer.MAX_VALUE) ticksSinceHit++;
        xpCooldown = 20; // no XP orb pickups: the orb's collision runs inside this tick's update
        boolean wasOnGround = onGround;
        double y0 = posY;
        super.onUpdate();
        onUpdateEntity(); // the physics a real player's movement packets would drive
        shadowY = PracticeRules.shadowStep(shadowY, onGround, wasOnGround, posY > y0);
        groundedTicks = onGround ? groundedTicks + 1 : 0;
        if (!hasHome) {
            if (onGround) {
                hasHome = true;
                homeX = posX;
                homeY = posY;
                homeZ = posZ;
            } else if (posY < 0) {
                PracticeDummies.remove(); // fell out of the world before it ever stood: no spot to return to
                return;
            }
        } else if (PracticeRules.shouldReturn(ticksSinceHit, groundedTicks, atHome())
                || ClutchRules.shouldVoidReset(posY, true, homeY) && !groundBelow()) {
            PracticeDummies.returnHome(this);
        }
    }

    boolean atHome() {
        return getDistanceSq(homeX, homeY, homeZ) < 0.01;
    }

    /** True when any block lies under the dummy's column: it will land, not fall into the void. */
    private boolean groundBelow() {
        int x = MathHelper.floor_double(posX), z = MathHelper.floor_double(posZ);
        for (int y = Math.min(MathHelper.floor_double(posY), 255); y >= 0; y--) {
            if (!worldObj.isAirBlock(new BlockPos(x, y, z))) return true;
        }
        return false;
    }

    @Override
    public boolean attackEntityFrom(DamageSource source, float amount) {
        knocked = false;
        double mx = motionX, my = motionY, mz = motionZ;
        boolean hit = super.attackEntityFrom(source, amount);
        if (hit && source != DamageSource.fall) ticksSinceHit = 0;
        Entity attacker = source.getEntity();
        if (hit && knocked && "player".equals(source.getDamageType()) && attacker instanceof EntityPlayer
                && source.getSourceOfDamage() == attacker) {
            EntityPlayer player = (EntityPlayer) attacker;
            // Vanilla counts the sprint before the hit and clears it after (EntityPlayer.attackTargetEntityWithCurrentItem).
            int extra = (player.isSprinting() ? 1 : 0) + EnchantmentHelper.getKnockbackModifier(player);
            pendingKnock = PracticeRules.meleeKnockback(shadowY, player.posX - posX, player.posZ - posZ,
                    player.rotationYaw, extra);
            pendingFrom[0] = mx;
            pendingFrom[1] = my;
            pendingFrom[2] = mz;
        }
        knocked = false;
        return hit;
    }

    @Override
    public void knockBack(Entity source, float strength, double dx, double dz) {
        knocked = true;
        super.knockBack(source, strength, dx, dz);
    }

    /** Never dies: every hit flashes and sounds, then health is full again. */
    @Override
    protected void damageEntity(DamageSource source, float amount) {
        super.damageEntity(source, amount);
        setHealth(getMaxHealth());
    }
}
