package com.goodcontent.depthscaledcaveencounters;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraftforge.event.entity.living.MobSpawnEvent;
import net.minecraftforge.eventbus.api.Event;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.event.AddReloadListenerEvent;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.event.entity.EntityLeaveLevelEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;

public final class DepthDirectorEvents {
    private DepthDirectorEvents() {}

    @SubscribeEvent
    public static void addReloadListeners(AddReloadListenerEvent event) {
        event.addListener(EcologyRegistry.INSTANCE);
        event.addListener(GeologicalRegistry.INSTANCE);
        event.addListener(WaterwayRegistry.INSTANCE);
    }

    @SubscribeEvent
    public static void serverTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        if (!DirectorConfig.ENABLED.get()) {
            DirectorRuntime.INSTANCE.stopDebugRuns(event.getServer());
        } else {
            DirectorRuntime.INSTANCE.tick(event.getServer());
            WaterwayDirector.INSTANCE.tick(event.getServer());
        }
    }

    @SubscribeEvent
    public static void naturalPlacement(MobSpawnEvent.SpawnPlacementCheck event) {
        if ((event.getSpawnType() == MobSpawnType.NATURAL || event.getSpawnType() == MobSpawnType.CHUNK_GENERATION)
                && BornEncounters.exclusive(ForgeRegistries.ENTITY_TYPES.getKey(event.getEntityType()), DirectorConfig.ENABLED.get()))
            event.setResult(Event.Result.DENY);
    }

    @SubscribeEvent
    public static void surfacePunishment(TickEvent.PlayerTickEvent event) {
        if (event.phase == TickEvent.Phase.END && event.player instanceof ServerPlayer player && player.tickCount % 20 == 0)
            BornEncounters.deliver(player);
    }

    @SubscribeEvent
    public static void entityJoined(EntityJoinLevelEvent event) {
        if (event.getLevel() instanceof ServerLevel level && event.getEntity() instanceof Mob mob) {
            if (mob.getPersistentData().hasUUID(DirectorDebugRun.MOB_TAG)
                    && !DirectorRuntime.INSTANCE.debugEncounter(mob.getPersistentData().getUUID(DirectorDebugRun.MOB_TAG))) {
                event.setCanceled(true);
                mob.discard();
                return;
            }
            // Reserved offspring are owned and restored only by the actual insertion completion.
            if (SpawnLocator.isDirectorMob(mob) && !DirectorLineages.awaitingOffspringInsertion(level, mob))
                DirectorRuntime.INSTANCE.registerMob(mob);
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void livingDied(LivingDeathEvent event) {
        if (event.isCanceled() || !(event.getEntity().level() instanceof ServerLevel level)) return;
        if (event.getEntity() instanceof Mob mob && SpawnLocator.isDirectorMob(mob)
                && !DirectorLineages.hasLoadedIncumbent(level.getServer(), mob)) {
            DirectorLineages.died(mob);
            DirectorRuntime.INSTANCE.removeMob(mob.getUUID());
        }
        if (event.getEntity() instanceof ServerPlayer player) {
            DirectorRuntime.INSTANCE.playerDied(player.server, player.getUUID());
        }
    }

    @SubscribeEvent
    public static void entityLeft(EntityLeaveLevelEvent event) {
        if (!event.getLevel().isClientSide()) DirectorLineages.removed(event.getEntity());
    }

    @SubscribeEvent
    public static void playerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            DirectorRuntime.INSTANCE.playerLoggedIn(player);
        }
    }

    @SubscribeEvent
    public static void playerChangedDimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            DirectorRuntime.INSTANCE.stopDebug(player.server, player.getUUID());
            DirectorRuntime.INSTANCE.dimensionChanged(player.getUUID(), event.getFrom().location(),
                    player.serverLevel().dimension().location());
        }
    }

    @SubscribeEvent
    public static void playerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            DirectorRuntime.INSTANCE.stopDebug(player.server, player.getUUID());
            DirectorRuntime.INSTANCE.playerLoggedOut(player.getUUID());
        }
    }

    @SubscribeEvent
    public static void serverStopping(ServerStoppingEvent event) {
        DirectorRuntime.INSTANCE.stopDebugRuns(event.getServer());
        DirectorRuntime.INSTANCE.persist(event.getServer());
    }

    @SubscribeEvent
    public static void serverStopped(ServerStoppedEvent event) {
        DirectorRuntime.INSTANCE.reset();
        GeologicalRegistry.INSTANCE.serverStopped();
    }

    @SubscribeEvent
    public static void registerCommands(RegisterCommandsEvent event) {
        DirectorCommands.register(event.getDispatcher());
    }
}
