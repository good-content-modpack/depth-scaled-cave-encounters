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
@Mixin(targets = {"net.mcreator.borninchaosv.procedures.KillinganimalsProcedure",
        "net.mcreator.borninchaosv.procedures.KillingVillagersProcedure"}, remap = false)
public abstract class BornKillMixin {
    @WrapOperation(method = "execute(Lnet/minecraftforge/eventbus/api/Event;Lnet/minecraft/world/level/LevelAccessor;DDDLnet/minecraft/world/entity/Entity;Lnet/minecraft/world/entity/Entity;)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/EntityType;spawn(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/MobSpawnType;)Lnet/minecraft/world/entity/Entity;", remap = true),
            require = 3, allow = 3)
    private static Entity director$punishment(EntityType<?> type, ServerLevel level, BlockPos pos, MobSpawnType reason,
            Operation<Entity> original, Event event, LevelAccessor world, double x, double y, double z, Entity victim, Entity actor) {
        return BornEncounters.punishment(actor, type, level, pos, reason, original);
    }
}
