package com.goodcontent.depthscaledcaveencounters.mixin;

import com.goodcontent.depthscaledcaveencounters.BornEncounters;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.level.LevelAccessor;
import net.minecraftforge.eventbus.api.Event;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

@Pseudo
@Mixin(targets = "net.mcreator.borninchaosv.procedures.LifestealerAtackProcedure", remap = false)
public abstract class BornAttackMixin {
    private static final String TARGET = "execute(Lnet/minecraftforge/eventbus/api/Event;Lnet/minecraft/world/level/LevelAccessor;DDDLnet/minecraft/world/entity/Entity;Lnet/minecraft/world/entity/Entity;)V";
    @WrapOperation(method = TARGET, at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;discard()V", remap = true), require = 1, allow = 1)
    private static void director$discard(Entity parent, Operation<Void> original) {
        if (!BornEncounters.owned(parent)) original.call(parent);
    }

    @WrapOperation(method = TARGET, at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/EntityType;spawn(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/MobSpawnType;)Lnet/minecraft/world/entity/Entity;", remap = true), require = 1, allow = 1)
    private static Entity director$transform(EntityType<?> type, ServerLevel level, BlockPos pos, MobSpawnType reason,
            Operation<Entity> original, Event event, LevelAccessor world, double x, double y, double z, Entity victim, Entity parent) {
        return BornEncounters.transform(parent, type, level, pos, reason, original);
    }
}
