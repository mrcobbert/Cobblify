package com.bedwarsqol.mixin;

import net.minecraft.entity.EntityTracker;
import net.minecraft.entity.EntityTrackerEntry;
import net.minecraft.util.IntHashMap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Practice dummy: the server's per-entity tracker entries (private), read to learn when the owner's client starts
 * seeing the dummy, because the spawn packet it gets then carries no head yaw.
 */
@Mixin(EntityTracker.class)
public interface EntityTrackerAccessor {

    @Accessor("trackedEntityHashTable")
    IntHashMap<EntityTrackerEntry> bedwarsqol$entries();
}
