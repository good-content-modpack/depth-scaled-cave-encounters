package com.goodcontent.depthscaledcaveencounters;

import com.goodcontent.crossmodfixes.api.CausalMobSpawns;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.registries.ForgeRegistries;

/** BiC owns the triggers, counts, rewards and AI. Only its actual punishment insertions are deferred. */
public final class BornEncounters {
    private static final ResourceLocation KRAMPUS = BossPolicy.bic("krampus");
    private static final ResourceLocation HENCHMAN = BossPolicy.bic("krampus_henchman");
    static final String PENDING = "depth_scaled_cave_encounters:surface_punishments";
    private BornEncounters() {}

    static boolean exclusive(ResourceLocation id, boolean directorEnabled) {
        return KRAMPUS.equals(id) || HENCHMAN.equals(id) || (directorEnabled && id != null && BossPolicy.isBoss(id));
    }

    public static boolean owned(Entity entity) {
        return entity instanceof Mob mob && SpawnLocator.isDirectorMob(mob);
    }

    public static Entity transform(Entity parent, EntityType<?> type, ServerLevel level, BlockPos pos,
                                   MobSpawnType reason, Operation<Entity> original) {
        if (!owned(parent)) return original.call(type, level, pos, reason);
        if (parent.isRemoved()) return null;
        // The attack procedure discards before insertion; the tick procedure discards afterwards.
        // Hold the old occupant until the real, causally attributed insertion succeeds in either case.
        Entity child = CausalMobSpawns.as(parent, () -> original.call(type, level, pos, reason));
        if (child != null && owned(child) && level.getEntity(child.getUUID()) == child) parent.discard();
        return child;
    }

    public static Entity punishment(Entity actor, EntityType<?> type, ServerLevel level, BlockPos pos,
                                    MobSpawnType reason, Operation<Entity> original) {
        ResourceLocation id = ForgeRegistries.ENTITY_TYPES.getKey(type);
        if (!(actor instanceof ServerPlayer player) || (!KRAMPUS.equals(id) && !HENCHMAN.equals(id)))
            return original.call(type, level, pos, reason);
        if (level.dimension() == Level.OVERWORLD && level.hasChunkAt(pos)
                && player.getBlockY() >= DirectorRuntime.controlCeiling(level, player.blockPosition())
                && pos.getY() >= DirectorRuntime.controlCeiling(level, pos)) {
            Entity spawned = CausalMobSpawns.as(player, () -> original.call(type, level, pos, reason));
            if (spawned != null && level.getEntity(spawned.getUUID()) == spawned) return spawned;
        }
        owePunishment(player.getPersistentData(), id);
        return null;
    }

    static void owePunishment(CompoundTag data, ResourceLocation id) {
        CompoundTag saved = data.getCompound(Player.PERSISTED_NBT_TAG);
        CompoundTag pending = saved.getCompound(PENDING);
        int current = Math.max(0, pending.getInt(id.toString()));
        pending.putInt(id.toString(), current == Integer.MAX_VALUE ? current : current + 1);
        saved.put(PENDING, pending);
        data.put(Player.PERSISTED_NBT_TAG, saved);
    }

    static void deliver(ServerPlayer player) {
        ServerLevel level = player.serverLevel();
        if (level.dimension() != Level.OVERWORLD || !player.isAlive() || player.isSpectator()) return;
        CompoundTag saved = player.getPersistentData().getCompound(Player.PERSISTED_NBT_TAG);
        if (!saved.contains(PENDING) || player.getBlockY() < DirectorRuntime.controlCeiling(level, player.blockPosition())) return;
        CompoundTag pending = saved.getCompound(PENDING);
        ResourceLocation id = KRAMPUS;
        EntityType<?> type = pending.getInt(id.toString()) > 0 ? ExactEntityTypes.resolve(id) : null;
        if (type == null) {
            id = HENCHMAN;
            type = pending.getInt(id.toString()) > 0 ? ExactEntityTypes.resolve(id) : null;
        }
        if (type == null) return;
        for (int i = 0; i < 8; i++) {
            double angle = level.random.nextDouble() * Math.PI * 2;
            BlockPos column = player.blockPosition().offset((int) (Math.cos(angle) * 10), 0, (int) (Math.sin(angle) * 10));
            if (!level.hasChunkAt(column)) continue;
            BlockPos pos = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, column);
            if (Math.abs(pos.getY() - player.getBlockY()) > 5 || !level.getWorldBorder().isWithinBounds(pos)
                    || !level.getFluidState(pos.below()).isEmpty() || !level.getBlockState(pos.below()).isSolid()
                    || !level.noCollision(type.getDimensions().makeBoundingBox(Vec3.atBottomCenterOf(pos)))) continue;
            EntityType<?> selected = type;
            Entity spawned = CausalMobSpawns.as(player, () -> selected.spawn(level, pos, MobSpawnType.MOB_SUMMONED));
            if (spawned == null || level.getEntity(spawned.getUUID()) != spawned) return;
            int remaining = pending.getInt(id.toString()) - 1;
            if (remaining == 0) pending.remove(id.toString()); else pending.putInt(id.toString(), remaining);
            if (pending.isEmpty()) saved.remove(PENDING);
            return;
        }
    }
}
