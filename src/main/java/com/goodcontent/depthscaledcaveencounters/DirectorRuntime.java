package com.goodcontent.depthscaledcaveencounters;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.common.MinecraftForge;
import com.goodcontent.depthscaledcaveencounters.api.event.CavePressureStartedEvent;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

final class DirectorRuntime {
    static final DirectorRuntime INSTANCE = new DirectorRuntime();
    private static final int SECURE_PROBE_INTERVAL = 100;
    private static final double DISTRESS_HEALTH = 0.35;

    private final RandomSource random = RandomSource.create();
    private final Map<UUID, Encounter> encounters = new LinkedHashMap<>();
    private final Map<UUID, UUID> participantEncounter = new HashMap<>();
    private final Map<UUID, DirectorDebugRun> debugRuns = new HashMap<>();
    private final Set<UUID> directorMobs = new HashSet<>();
    private final Map<UUID, UUID> mobEncounter = new HashMap<>();
    private final FixedBreachAuthorizations fixedBreachAuthorized = new FixedBreachAuthorizations();
    private int spawnsThisSecond;
    private int spawnsThisTick;
    private long rateTick = Long.MIN_VALUE;
    private long rateSecond = Long.MIN_VALUE;
    private int roundRobinOffset;
    private boolean restored;

    private DirectorRuntime() {}

    void reset() {
        encounters.clear();
        participantEncounter.clear();
        debugRuns.clear();
        directorMobs.clear();
        mobEncounter.clear();
        fixedBreachAuthorized.clear();
        spawnsThisSecond = 0;
        spawnsThisTick = 0;
        rateTick = Long.MIN_VALUE;
        rateSecond = Long.MIN_VALUE;
        roundRobinOffset = 0;
        restored = false;
    }

    void reset(long seed) {
        reset();
        random.setSeed(seed);
    }

    void tick(MinecraftServer server) {
        if (!restored) {
            restore(server); restored = true;
            // Reserve legacy offspring and identify existing heavies before any resumed packet.
            for (UUID id : List.copyOf(directorMobs)) {
                Entity entity = findEntity(server, id);
                if (entity instanceof Mob mob) DirectorLineages.observe(mob);
            }
        }
        long now = server.overworld().getGameTime();
        ensureRateWindow(server);
        if (now % 20L == 0L) {
            cleanupMobs(server);
            updateInjuryRelief(server);
            updatePressure(server, now);
        }
        updateEncounters(server, now);
        processSpawnQueue(server, now);
        // Encounter state is authoritative in SavedData, so normal autosaves also
        // capture phase, ownership, and budget mutations between clean shutdowns.
        if (now % 20L == 0L) persist(server);
    }

    void persist(MinecraftServer server) {
        // Startup can fail before the Overworld exists or before saved encounters are restored.
        // In either case, writing an empty snapshot would be unsafe.
        if (!restored || server.overworld() == null) return;
        CompoundTag root = new CompoundTag();
        ListTag list = new ListTag();
        encounters.values().forEach(e -> {
            if (e.debug != null) return;
            CompoundTag tag = new CompoundTag(); tag.putUUID("Id", e.id); tag.putUUID("Family", e.family);
            ListTag people = new ListTag(); e.participants.forEach(id -> { CompoundTag p = new CompoundTag(); p.putUUID("Id", id); people.add(p); }); tag.put("Participants", people);
            if (e.pursuitTarget != null) tag.putUUID("Target", e.pursuitTarget);
            tag.putDouble("Depth", e.depth); tag.putString("Phase", e.phase.name()); tag.putLong("PhaseUntil", e.phaseUntil);
            tag.putLong("LastPacket", e.lastPacketAt); tag.putInt("Remaining", e.remainingBudget); tag.putInt("Spent", e.spentBudget);
            tag.putInt("NextSector", e.nextSector); tag.putString("SuspendedPhase", e.suspendedPhase.name()); tag.putLong("SuspendedTicks", e.suspendedTicks);
            tag.putString("Suspension", e.suspensionReason); tag.putString("Failure", e.lastFailure);
            tag.putString("LastSpawnHabitat", e.lastSpawnHabitat);
            if (e.boss != null) tag.putString("Boss", e.boss.toString());
            tag.putInt("Warning", e.profile.warningTicks()); tag.putInt("Surge", e.profile.surgeTicks()); tag.putInt("Recovery", e.profile.recoveryTicks());
            tag.putInt("Budget", e.profile.budgetPerPlayer()); tag.putInt("Active", e.profile.activeTargetPerPlayer()); tag.putInt("Interval", e.profile.packetIntervalTicks()); tag.putBoolean("Directions", e.profile.maximizeDirections());
            tag.putInt("Queued", e.queuedSpawns); tag.putInt("PacketSector", e.packetTelegraphSector);
            tag.putInt("PacketStateVersion", 1);
            if (e.packetWarningScope != null && (e.queuedSpawns > 0 || e.packetTelegraphUntil >= 0L)) {
                tag.putUUID("PacketRecipient", e.packetWarningScope.recipient());
                tag.putString("PacketDimension", e.packetWarningScope.level().toString());
            }
            tag.putLong("PacketTelegraphUntil", e.packetTelegraphUntil);
            tag.putBoolean("PacketContinuation", e.packetTelegraphContinuation);
            tag.putBoolean("HeavySpawned", e.heavySpawnedInPacket);
            tag.putBoolean("HasPacketPosition", e.packetTelegraphPosition != null);
            if (e.packetTelegraphPosition != null) {
                tag.putInt("PacketX", e.packetTelegraphPosition.getX());
                tag.putInt("PacketY", e.packetTelegraphPosition.getY());
                tag.putInt("PacketZ", e.packetTelegraphPosition.getZ());
            }
            CompoundTag packetCounts = new CompoundTag();
            e.packetCounts.forEach((id, count) -> packetCounts.putInt(id.toString(), count));
            tag.put("PacketCounts", packetCounts);
            if (e.blend != null) e.blend.save(tag);
            CompoundTag counts = new CompoundTag(); e.encounterCounts.forEach((id, count) -> counts.putInt(id.toString(), count)); tag.put("Counts", counts);
            list.add(tag);
        }); root.put("List", list); DirectorSavedData.get(server).encounters(root);
        CompoundTag mobs = new CompoundTag();
        mobEncounter.forEach((mob, encounter) -> {
            if (!debugEncounter(encounter)) mobs.putUUID(mob.toString(), encounter);
        });
        root.put("Mobs", mobs);
        DirectorSavedData.get(server).encounters(root);
    }

    private void restore(MinecraftServer server) {
        ListTag list = DirectorSavedData.get(server).encounters().getList("List", Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) {
            CompoundTag t = list.getCompound(i); List<UUID> people = new ArrayList<>();
            ListTag p = t.getList("Participants", Tag.TAG_COMPOUND); for (int j = 0; j < p.size(); j++) if (p.getCompound(j).hasUUID("Id")) people.add(p.getCompound(j).getUUID("Id"));
            if (people.isEmpty() || !t.hasUUID("Id")) continue;
            people = people.stream().distinct().toList();
            var phase = EncounterPersistencePolicy.parsePhase(t.getString("Phase"));
            var suspended = EncounterPersistencePolicy.parsePhase(t.getString("SuspendedPhase"));
            if (!EncounterPersistencePolicy.restoresLivePhase(phase, suspended)) continue;
            if (EncounterEcology.missingSavedFixedDefinition(t, EcologyRegistry.INSTANCE.definitions())) continue;
            DirectorPolicy.Profile profile = new DirectorPolicy.Profile(t.getInt("Warning"), t.getInt("Surge"), t.getInt("Recovery"), t.getInt("Budget"), t.getInt("Active"), t.getInt("Interval"), t.getBoolean("Directions"));
            EncounterEcology blend = EncounterEcology.restore(t, GeologicalRegistry.INSTANCE.definitions(),
                    EcologyRegistry.INSTANCE.definitions());
            Encounter e = new Encounter(t.getUUID("Id"), t.hasUUID("Family") ? t.getUUID("Family") : t.getUUID("Id"), people, blend, t.getDouble("Depth"), profile, t.getLong("PhaseUntil"), t.getInt("Remaining"), t.getInt("Spent"));
            e.phase = phase;
            if (phase == DirectorPolicy.Phase.SUSPENDED) e.suspendedPhase = suspended;
            if (t.contains("Boss")) {
                e.boss = ResourceLocation.tryParse(t.getString("Boss"));
                if (e.boss == null || BossPolicy.warning(e.boss) == null) {
                    // Never reinterpret an obsolete boss warning as an ordinary reinforcement wave.
                    e.phase = DirectorPolicy.Phase.RECOVERY;
                    e.boss = null;
                }
            }
            e.lastSpawnHabitat = t.contains("LastSpawnHabitat") ? t.getString("LastSpawnHabitat") : "legacy";
            e.lastPacketAt = t.getLong("LastPacket"); e.nextSector = t.getInt("NextSector"); e.suspendedTicks = Math.max(0L, t.getLong("SuspendedTicks")); e.suspensionReason = t.getString("Suspension"); e.lastFailure = t.getString("Failure");
            CompoundTag counts = t.getCompound("Counts"); for (String key : counts.getAllKeys()) try { e.encounterCounts.put(new ResourceLocation(key), counts.getInt(key)); } catch (RuntimeException ignored) { }
            CompoundTag packetCounts = t.getCompound("PacketCounts");
            Map<ResourceLocation, Integer> restoredPacketCounts = new HashMap<>();
            for (String key : packetCounts.getAllKeys()) try {
                restoredPacketCounts.put(new ResourceLocation(key), packetCounts.getInt(key));
            } catch (RuntimeException ignored) { }
            boolean hasPacketCoordinates = t.getBoolean("HasPacketPosition")
                    && t.contains("PacketX", Tag.TAG_INT) && t.contains("PacketY", Tag.TAG_INT)
                    && t.contains("PacketZ", Tag.TAG_INT);
            BlockPos packetPosition = hasPacketCoordinates
                    ? new BlockPos(t.getInt("PacketX"), t.getInt("PacketY"), t.getInt("PacketZ")) : null;
            boolean packetStateComplete = t.contains("PacketStateVersion", Tag.TAG_INT)
                    && t.contains("PacketTelegraphUntil", Tag.TAG_LONG)
                    && t.contains("PacketContinuation", Tag.TAG_BYTE)
                    && t.contains("HeavySpawned", Tag.TAG_BYTE)
                    && t.contains("PacketSector", Tag.TAG_INT)
                    && t.contains("HasPacketPosition", Tag.TAG_BYTE)
                    && t.contains("PacketCounts", Tag.TAG_COMPOUND)
                    && (!t.getBoolean("HasPacketPosition") || hasPacketCoordinates);
            int queueLimit = DirectorPolicy.packetSize(0, DirectorPolicy.scaleForPlayers(profile, people.size(),
                    DirectorConfig.GLOBAL_DIRECTOR_CAP.get()).activeTarget(), people.size());
            EncounterPersistencePolicy.PacketState packet = EncounterPersistencePolicy.restorePacket(
                    packetStateComplete ? t.getInt("PacketStateVersion") : 0,
                    t.getLong("PacketTelegraphUntil"), packetPosition,
                    t.getInt("PacketSector"),
                    t.getBoolean("PacketContinuation"), t.getInt("Queued"), queueLimit, t.getBoolean("HeavySpawned"),
                    restoredPacketCounts, t.contains("PacketCounts", Tag.TAG_COMPOUND), e.encounterCounts);
            e.packetTelegraphUntil = packet.telegraphUntil();
            e.packetTelegraphPosition = packet.position();
            e.packetTelegraphSector = packet.sector();
            e.packetTelegraphContinuation = packet.continuation();
            e.queuedSpawns = packet.queued();
            e.heavySpawnedInPacket = packet.heavySpawned();
            e.packetCounts.putAll(packet.packetCounts());
            if (e.packetTelegraphPosition != null && (e.queuedSpawns > 0 || e.packetTelegraphUntil >= 0L)) {
                e.packetWarningScope = EncounterPersistencePolicy.warningScope(
                        t.hasUUID("PacketRecipient") ? t.getUUID("PacketRecipient") : null,
                        ResourceLocation.tryParse(t.getString("PacketDimension")));
                if (e.packetWarningScope == null || !people.contains(e.packetWarningScope.recipient())) {
                    invalidatePacketScope(e);
                } else {
                    // The recipient has a new client session. Reissue the entire lead before using saved work.
                    e.packetNeedsFreshLead = true;
                    if (e.queuedSpawns > 0) e.packetTelegraphContinuation = true;
                }
            }
            if (t.hasUUID("Target") && e.participants.contains(t.getUUID("Target"))) e.pursuitTarget = t.getUUID("Target");
            encounters.put(e.id, e);
            e.participants.forEach(id -> participantEncounter.put(id, e.id));
        }
        CompoundTag mobs = DirectorSavedData.get(server).encounters().getCompound("Mobs");
        for (String key : mobs.getAllKeys()) try {
            UUID mob = UUID.fromString(key), owner = mobs.getUUID(key);
            directorMobs.add(mob);
            if (encounters.containsKey(owner)) mobEncounter.put(mob, owner);
        } catch (RuntimeException ignored) { }
    }

    void registerMob(Mob mob) {
        if (CaveNativeRootBridge.provisional(mob)) return;
        if (SpawnLocator.isDirectorMob(mob)) {
            if (mob.level() instanceof ServerLevel level && DirectorLineages.hasLoadedIncumbent(level.getServer(), mob)) return;
            directorMobs.add(mob.getUUID());
            DirectorLineages.observe(mob);
            UUID owner = DirectorLineages.encounterOf(mob);
            if (owner != null && encounters.containsKey(owner)) mobEncounter.put(mob.getUUID(), owner);
            SpawnLocator.restoreDirectorMob(mob);
        }
    }

    void removeMob(UUID id) { directorMobs.remove(id); mobEncounter.remove(id); }
    boolean tracksMob(UUID id) { return directorMobs.contains(id) || mobEncounter.containsKey(id); }

    int activeDirectorMobCount() { return directorMobs.size(); }
    boolean restored() { return restored; }

    private void ensureRateWindow(MinecraftServer server) {
        long tick = server.overworld().getGameTime();
        if (rateTick != tick) { rateTick = tick; spawnsThisTick = 0; }
        long second = Math.floorDiv(tick, 20);
        if (rateSecond != second) { rateSecond = second; spawnsThisSecond = 0; }
    }

    private int admissionAllowance(MinecraftServer server) {
        ensureRateWindow(server);
        return DirectorPolicy.globalSpawnAllowance(Math.max(0, DirectorConfig.MAX_SPAWNS_PER_TICK.get() - spawnsThisTick),
                DirectorConfig.MAX_SPAWNS_PER_SECOND.get(), spawnsThisSecond,
                DirectorConfig.GLOBAL_DIRECTOR_CAP.get(), directorMobs.size() + DirectorLineages.pending(server));
    }

    boolean reserveAdmission(MinecraftServer server) {
        if (admissionAllowance(server) <= 0) return false;
        // Count real insertion attempts, including rollbacks, so failures cannot multiply work.
        spawnsThisTick++;
        spawnsThisSecond++;
        return true;
    }

    RootAuthority rootAuthority(UUID encounterId, UUID familyId) {
        Encounter reserved = encounterId == null ? null : encounters.get(encounterId);
        return new RootAuthority() {
            @Override public RootCharge reserve(int cost) { return reserveRootCost(encounterId, cost); }
            @Override public boolean allowsInitialReplacement() { return reserved != null && stillValid(); }
            @Override public boolean stillValid() {
                return reserved != null && RootAuthorityRules.liveOwner(encounters.get(encounterId) == reserved,
                        familyId, reserved.family, reserved.phase, reserved.packetTelegraphUntil, reserved.queuedSpawns);
            }
        };
    }

    /** The in-flight original slot is already included: never reserve or debit a second admission. */
    boolean reservedRootSlotStillFits(MinecraftServer server) {
        return RootAuthorityRules.heldSlotFits(directorMobs.size(), DirectorLineages.pending(server),
                DirectorConfig.GLOBAL_DIRECTOR_CAP.get(), spawnsThisTick, DirectorConfig.MAX_SPAWNS_PER_TICK.get(),
                spawnsThisSecond, DirectorConfig.MAX_SPAWNS_PER_SECOND.get());
    }

    RootCharge reserveRootCost(UUID encounterId, int cost) {
        if (encounterId == null || encounterId.equals(new UUID(0, 0))) return new RootCharge(() -> {});
        Encounter encounter = encounters.get(encounterId);
        if (encounter == null || cost > encounter.remainingBudget) return null;
        encounter.remainingBudget -= cost;
        encounter.spentBudget += cost;
        return new RootCharge(() -> {
            encounter.remainingBudget += cost;
            encounter.spentBudget -= cost;
        });
    }

    static final class RootCharge implements AutoCloseable {
        private final Runnable rollback;
        private boolean committed, closed;
        RootCharge(Runnable rollback) { this.rollback = rollback; }
        void commit() {
            if (closed) throw new IllegalStateException("Closed root admission");
            committed = true;
        }
        @Override public void close() {
            if (closed) return;
            closed = true;
            if (!committed) rollback.run();
        }
    }

    void descendantAdded(Mob mob, UUID encounter) {
        registerMob(mob);
        if (encounters.containsKey(encounter)) mobEncounter.put(mob.getUUID(), encounter);
    }

    LegacyOwner reserveLegacy(Mob mob, int requestedCredits) {
        UUID id = mobEncounter.get(mob.getUUID());
        Encounter encounter = id == null ? null : encounters.get(id);
        int granted = encounter == null ? 0 : Math.min(requestedCredits, Math.max(0, encounter.remainingBudget));
        if (encounter != null) { encounter.remainingBudget -= granted; encounter.spentBudget += granted; }
        ResourceLocation species = ForgeRegistries.ENTITY_TYPES.getKey(mob.getType());
        boolean heavy = GeologicalRegistry.INSTANCE.isHeavy(species)
                || EcologyRegistry.INSTANCE.definitions().values().stream().flatMap(e -> e.roster().stream())
                .anyMatch(e -> e.entity().equals(species) && e.role() == EcologyDefinition.Role.HEAVY);
        return new LegacyOwner(encounter == null ? new UUID(0, 0) : encounter.id,
                encounter == null ? mob.getUUID() : encounter.family, granted, heavy);
    }

    record LegacyOwner(UUID encounter, UUID family, int credits, boolean heavy) {}

    void playerLoggedIn(ServerPlayer player) {
        fixedBreachAuthorized.loggedIn(player.getUUID(), player.serverLevel().dimensionType().natural(),
                player.serverLevel().dimension().location());
    }

    void dimensionChanged(UUID player, ResourceLocation source, ResourceLocation destination) {
        fixedBreachAuthorized.dimensionChanged(player, source, destination);
        revokeWarningsFor(player);
    }

    void playerLoggedOut(UUID player) {
        fixedBreachAuthorized.loggedOut(player);
        revokeWarningsFor(player);
    }

    private void revokeWarningsFor(UUID player) {
        Encounter encounter = encounters.get(participantEncounter.get(player));
        if (encounter != null && encounter.packetWarningScope != null
                && encounter.packetWarningScope.recipient().equals(player)) invalidatePacketScope(encounter);
    }

    boolean isParticipant(ServerPlayer player) {
        return player != null && participantEncounter.containsKey(player.getUUID())
                && encounters.containsKey(participantEncounter.get(player.getUUID()));
    }

    void playerDied(MinecraftServer server, UUID player) {
        if (stopDebug(server, player)) return;
        DirectorSavedData.get(server).reset(player);
        revokeWarningsFor(player);
        UUID encounterId = participantEncounter.remove(player);
        Encounter encounter = encounterId == null ? null : encounters.get(encounterId);
        if (encounter != null) {
            encounter.participants.remove(player);
            encounter.replacePursuitTarget();
        }
    }

    boolean debugEncounter(UUID id) {
        Encounter encounter = encounters.get(id);
        return encounter != null && encounter.debug != null;
    }

    void stopDebugRuns(MinecraftServer server) {
        for (UUID player : List.copyOf(debugRuns.keySet())) stopDebug(server, player);
    }

    boolean stopDebug(MinecraftServer server, UUID player) {
        if (debugRuns.remove(player) == null) return false;
        UUID encounterId = participantEncounter.get(player);
        if (debugEncounter(encounterId)) {
            participantEncounter.remove(player);
            encounters.remove(encounterId);
            DirectorLineages.discardDebug(server, encounterId);
        }
        return true;
    }

    String control(ServerPlayer player, String action) {
        UUID id = player.getUUID();
        DirectorDebugRun run = debugRuns.get(id);
        Encounter encounter = encounters.get(participantEncounter.get(id));
        long now = player.server.overworld().getGameTime();
        if (action.equals("start") || action.equals("gauntlet")) {
            if (!DirectorConfig.ENABLED.get() || !restored) return "Director disabled or not yet restored";
            if (run != null || encounter != null) return "Player already has an encounter or debug run";
            if (!eligible(player)) return "Requires a living Survival/Adventure player in a controlled cave";
            debugRuns.put(id, new DirectorDebugRun(peekTrack(player), action.equals("gauntlet")));
            return null;
        }
        if (run == null) return "No debug run for this player; natural encounters cannot be controlled";
        switch (action) {
            case "stop" -> stopDebug(player.server, id);
            case "pause" -> {
                if (run.paused()) return "Debug run already paused";
                run.pause(now);
            }
            case "resume" -> {
                if (!run.paused()) return "Debug run is not paused";
                long delay = run.resume(now);
                if (run.track.recoveryUntil() > now - delay) run.track.recoveryUntil(run.track.recoveryUntil() + delay);
                if (encounter != null) {
                    encounter.phaseUntil += delay;
                    if (encounter.packetTelegraphUntil >= 0) encounter.packetTelegraphUntil += delay;
                    if (encounter.lastPacketAt >= 0) encounter.lastPacketAt += delay;
                }
            }
            case "advance" -> {
                if (run.paused()) return "Resume the debug run first";
                if (encounter == null) run.advancePressure();
                else if (encounter.phase == DirectorPolicy.Phase.SUSPENDED) return "Suspended: " + encounter.suspensionReason;
                else if (encounter.phase == DirectorPolicy.Phase.RECOVERY && encounter.boss != null
                        && bossNear(player.server, List.of(player))) return "Boss still nearby";
                else encounter.phaseUntil = now; // The ordinary tick still validates the transition.
            }
            default -> { return "Unknown debug action"; }
        }
        return null;
    }

    List<String> list(MinecraftServer server) {
        List<String> lines = new ArrayList<>();
        for (Encounter e : encounters.values()) {
            var players = e.participants.stream().map(id -> {
                ServerPlayer player = server.getPlayerList().getPlayer(id);
                return player == null ? id.toString() : player.getScoreboardName();
            }).toList();
            lines.add("encounter=" + e.id + " phase=" + e.phase + " participants=" + players
                    + " debug=" + (e.debug == null ? "none" : e.debug.mode()));
        }
        debugRuns.forEach((id, run) -> {
            ServerPlayer player = server.getPlayerList().getPlayer(id);
            if (player != null && !participantEncounter.containsKey(id)) lines.add(status(player));
        });
        return lines;
    }

    private DirectorSavedData.Track track(DirectorSavedData data, UUID player) {
        DirectorDebugRun run = debugRuns.get(player);
        return run == null ? data.track(player) : run.track;
    }

    private DirectorSavedData.Track peekTrack(ServerPlayer player) {
        DirectorDebugRun run = debugRuns.get(player.getUUID());
        if (run != null) return run.track;
        DirectorSavedData saved = DirectorSavedData.peek(player.server);
        return saved == null ? null : saved.peekTrack(player.getUUID());
    }

    String status(ServerPlayer player) {
        var track = peekTrack(player);
        var run = debugRuns.get(player.getUUID());
        var encounter = encounters.get(participantEncounter.get(player.getUUID()));
        long tick = player.server.overworld().getGameTime();
        long now = run == null ? tick : run.now(tick);
        long recovery = track == null ? 0 : Math.max(0, track.recoveryUntil() - now);
        String blocker = !DirectorConfig.ENABLED.get() ? "disabled" : run != null && run.paused() ? "paused"
                : encounter != null ? encounter.suspensionReason : !eligible(player) ? "ineligible"
                : recovery > 0 ? "recovery" : healthRatio(List.of(player)) < DISTRESS_HEALTH ? "distress"
                : track != null && track.probeFailures() >= 3 ? "secured" : bossNear(player.server, List.of(player)) ? "boss_near" : "none";
        long remaining = encounter == null ? 0 : encounter.phase == DirectorPolicy.Phase.SUSPENDED
                ? encounter.suspendedTicks : Math.max(0, encounter.phaseUntil - now);
        return "player=" + player.getScoreboardName() + " pressure=" + format(track == null ? 0 : track.pressure())
                + " eligible=" + eligible(player) + " blocker=" + blocker + " recovery_ticks=" + recovery
                + " phase=" + (encounter == null ? "build_up" : encounter.phase.name().toLowerCase(java.util.Locale.ROOT))
                + " phase_ticks_left=" + remaining + " debug=" + (run == null ? "none" : run.mode());
    }

    String inspect(ServerPlayer player) {
        DirectorSavedData.Track track = peekTrack(player);
        UUID encounterId = participantEncounter.get(player.getUUID());
        Encounter encounter = encounterId == null ? null : encounters.get(encounterId);
        double depth = depth(player);
        EncounterEcology blend = encounter == null ? ecologyFor(player) : encounter.blend;
        String locality = player.serverLevel().dimension().location() + "@" + player.blockPosition().toShortString();
        String target = "none";
        if (encounter != null && encounter.pursuitTarget != null) {
            ServerPlayer pursued = player.server.getPlayerList().getPlayer(encounter.pursuitTarget);
            target = pursued == null ? "offline:" + encounter.pursuitTarget
                    : pursued.getGameProfile().getName() + "@"
                    + pursued.serverLevel().dimension().location() + ":" + pursued.blockPosition().toShortString();
        }
        String approach = encounter == null || encounter.packetTelegraphPosition == null ? "none"
                : encounter.packetTelegraphPosition.toShortString() + "/sector=" + encounter.packetTelegraphSector;
        var geology = GeologicalRegistry.INSTANCE.sample(player.serverLevel(), player.blockPosition());
        return status(player) + " locality=" + locality + " depth=" + format(depth)
                + " ecology=" + (blend == null ? "native" : blend.label())
                + " encounter=" + (encounter == null ? "none" : encounter.id)
                + " family=" + (encounter == null ? "none" : encounter.family)
                + " queued=" + (encounter == null ? 0 : encounter.queuedSpawns)
                + " target=" + target + " participants=" + (encounter == null ? 0 : encounter.participants.size())
                + " warned_approach=" + approach
                + " spent=" + (encounter == null ? 0 : encounter.spentBudget)
                + " remaining=" + (encounter == null ? 0 : encounter.remainingBudget)
                + " active=" + (encounter == null ? 0 : activeNear(player.server, encounter.players(player.server)))
                + " suspension=" + (encounter == null || encounter.phase != DirectorPolicy.Phase.SUSPENDED
                    ? "none" : encounter.suspensionReason)
                + " last_failure=" + (encounter == null ? "none" : encounter.lastFailure)
                + " route_failures=" + (track == null ? 0 : track.probeFailures())
                + " geology=" + geology.label() + " geology_samples=" + geology.mappedSamples()
                + " geology_fallback=" + geology.fallback()
                + " last_spawn_habitat=" + (encounter == null ? "none" : encounter.lastSpawnHabitat)
                + " ecology_source=" + (blend == null ? "native" : blend.source())
                + " boss_encounter=" + (encounter != null && encounter.boss != null)
                + " geology_reload_failure=" + GeologicalRegistry.INSTANCE.reloadFailure()
                + DirectorLineages.inspect(player.server);
    }

    private void updatePressure(MinecraftServer server, long now) {
        DirectorSavedData data = DirectorSavedData.get(server);
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (participantEncounter.containsKey(player.getUUID()) || debugRuns.containsKey(player.getUUID())) continue;
            DirectorSavedData.Track track = data.track(player.getUUID());
            ServerLevel level = player.serverLevel();
            if (!DepthMath.isControlled(player.blockPosition().getY(), controlCeiling(level, player.blockPosition()))) {
                track.pressure(DirectorPolicy.advancePressure(track.pressure(), 0.0, 1.0,
                        false, false, false, 0.0, false, true,
                        DirectorConfig.SURFACE_DECAY_SECONDS.get()));
            }
        }

        List<List<ServerPlayer>> groups = groups(server.getPlayerList().getPlayers().stream()
                .filter(this::eligible).filter(player -> !participantEncounter.containsKey(player.getUUID())
                        && !debugRuns.containsKey(player.getUUID())).toList());
        debugRuns.forEach((id, run) -> {
            ServerPlayer player = server.getPlayerList().getPlayer(id);
            if (player != null && !run.paused() && !participantEncounter.containsKey(id) && eligible(player))
                groups.add(List.of(player));
        });
        for (List<ServerPlayer> group : groups) {
            DirectorDebugRun debug = debugRuns.get(group.get(0).getUUID());
            ServerLevel level = group.get(0).serverLevel();
            boolean route = true;
            if (now % SECURE_PROBE_INTERVAL == 0L) {
                route = SpawnLocator.hasApproach(level, group, random);
                for (ServerPlayer player : group) {
                    DirectorSavedData.Track track = track(data, player.getUUID());
                    track.probeFailures(DirectorPolicy.routeFailures(track.probeFailures(), true, route));
                }
            }
            boolean secured = group.stream().allMatch(player -> track(data, player.getUUID()).probeFailures() >= 3);
            boolean distressed = healthRatio(group) < DISTRESS_HEALTH;
            double averageMaims = averageInjuryRelief(group, data);

            Vec3 center = center(group);
            ServerPlayer ecologyPlayer = group.get(0);
            boolean fixedBreachEcology = FixedBreachEligibility.fixedBreachEcologyId(
                    level.dimensionType().natural(), level.dimension().location(),
                    fixedBreachAuthorized.contains(ecologyPlayer.getUUID())) != null;
            EncounterEcology blend = ecologyFor(level, center, ecologyPlayer);
            // Fail closed if the optional datapack ecology is absent or invalid. A null
            // blend otherwise means biome-native selection, which is not the fixed-breach roster.
            if (fixedBreachEcology && blend == null) continue;
            int minimum = blend == null ? DirectorPolicy.NATIVE_CADENCE_MIN : blend.average(EcologyDefinition::cadenceMinimumSeconds);
            int maximum = blend == null ? DirectorPolicy.NATIVE_CADENCE_MAX : blend.average(EcologyDefinition::cadenceMaximumSeconds);
            for (ServerPlayer player : group) {
                DirectorSavedData.Track track = track(data, player.getUUID());
                double depth = depth(player);
                double cadence = DirectorPolicy.cadenceSeconds(minimum, maximum, track.jitter());
                double previousPressure = track.pressure();
                double next = DirectorPolicy.advancePressure(previousPressure, depth, cadence,
                        true, secured, distressed, averageMaims, now < track.recoveryUntil(),
                        false, DirectorConfig.SURFACE_DECAY_SECONDS.get());
                track.pressure(debug == null ? next : debug.pressure(previousPressure, next, cadence, depth));
                if (previousPressure <= 0.0 && track.pressure() > 0.0)
                    MinecraftForge.EVENT_BUS.post(new CavePressureStartedEvent(player, now));
            }
            if (!secured && !distressed
                    && group.stream().anyMatch(player -> track(data, player.getUUID()).pressure() >= 1.0)
                    && !bossNear(server, group)) {
                createEncounter(server, group, blend, group.stream().mapToDouble(this::depth).average().orElse(0.0), now);
            }
        }
    }

    private void createEncounter(MinecraftServer server, List<ServerPlayer> group, EncounterEcology blend,
                                 double depth, long now) {
        DirectorPolicy.Profile profile = profile(blend, depth, random);
        ResourceLocation boss = null;
        DirectorSavedData tracks = DirectorSavedData.get(server);
        if (blend != null && !blend.votes().isEmpty() && depth >= BossPolicy.MIN_DEPTH
                && group.stream().allMatch(p -> track(tracks, p.getUUID()).bossReady(now) && depth(p) >= BossPolicy.MIN_DEPTH)
                && activeNear(server, group) == 0 && random.nextDouble() < BossPolicy.chance(depth)) {
            var choice = GeologicalRegistry.INSTANCE.chooseDirector(group.get(0).serverLevel(), BlockPos.containing(center(group)),
                    random, true, profile.budgetPerPlayer(), e -> e.role() == EcologyDefinition.Role.BOSS);
            if (choice != null) {
                boss = choice.entry().roster().entity();
                profile = BossPolicy.profile(profile, 15 + random.nextInt(11));
            }
        }
        Encounter encounter = new Encounter(UUID.randomUUID(), group.stream().map(ServerPlayer::getUUID).toList(), blend,
                depth, profile, now + profile.warningTicks());
        encounter.boss = boss;
        encounter.debug = debugRuns.get(group.get(0).getUUID());
        encounters.put(encounter.id, encounter);
        if (PlaytestDiagnostics.LOG.enabled("director")) PlaytestDiagnostics.LOG.debug("director", "director.encounter", com.goodcontent.depthscaledcaveencounters.diagnostics.PlaytestLog.Context.server("", now),
                "created", "pressure_admitted", () -> com.goodcontent.depthscaledcaveencounters.diagnostics.PlaytestLog.fields(
                    "encounter", encounter.id, "family", encounter.family, "participants", group.size(), "budget", encounter.remainingBudget));
        DirectorSavedData data = DirectorSavedData.get(server);
        for (ServerPlayer player : group) {
            participantEncounter.put(player.getUUID(), encounter.id);
            DirectorSavedData.Track track = track(data, player.getUUID());
            track.pressure(0.0);
            track.probeFailures(0);
            track.rerollJitter(random);
        }
        List<ServerPlayer> pursuit = encounter.pursuitPlayers(server, this::eligible);
        if (!pursuit.isEmpty()) playWarning(pursuit.get(0).serverLevel(), boss == null ? pursuit : group, encounter);
    }

    private EncounterEcology ecologyFor(ServerPlayer player) {
        return ecologyFor(player.serverLevel(), player.position(), player);
    }

    private EncounterEcology ecologyFor(ServerLevel level, Vec3 position, ServerPlayer player) {
        ResourceLocation fixedEcology = FixedBreachEligibility.fixedBreachEcologyId(
                level.dimensionType().natural(), level.dimension().location(),
                fixedBreachAuthorized.contains(player.getUUID()));
        if (fixedEcology != null) {
            EcologyDefinition definition = EcologyRegistry.INSTANCE.definition(fixedEcology);
            return definition == null ? null : EncounterEcology.fixed(definition);
        }
        return level.dimension() == Level.OVERWORLD
                ? EncounterEcology.geological(GeologicalRegistry.INSTANCE.sample(level, BlockPos.containing(position))) : null;
    }

    private void updateEncounters(MinecraftServer server, long now) {
        mergeRejoinedEncounters(server, now);
        List<Encounter> localityChildren = new ArrayList<>();
        Iterator<Encounter> iterator = encounters.values().iterator();
        while (iterator.hasNext()) {
            Encounter encounter = iterator.next();
            if (encounter.participants.isEmpty()) {
                retire(server, encounter, iterator, now);
                continue;
            }
            if (encounter.debug != null && encounter.debug.paused()) continue;
            List<ServerPlayer> players = encounter.players(server);
            if (players.isEmpty()) {
                suspend(encounter, now, "participants_offline");
                continue;
            }
            // An escalation is one indivisible warning and admission, never one per split party.
            if (encounter.boss == null && splitSeparatedEncounter(server, encounter, players, now, localityChildren)) {
                iterator.remove();
                continue;
            }
            if (encounter.phase == DirectorPolicy.Phase.SUSPENDED
                    && encounter.suspendedPhase == DirectorPolicy.Phase.RECOVERY) {
                finishResumption(encounter, now, "recovery_participant_online");
                DirectorSavedData data = DirectorSavedData.get(server);
                encounter.participants.forEach(player -> track(data, player).recoveryUntil(encounter.phaseUntil));
                if (now >= encounter.phaseUntil) retire(server, encounter, iterator, now);
                continue;
            }
            if (encounter.boss != null && encounter.phase != DirectorPolicy.Phase.RECOVERY
                    && players.stream().noneMatch(this::eligibleBossTarget)) {
                beginRecovery(server, encounter, now); // Leaving the depths is a valid escape.
                continue;
            }
            if (encounter.phase == DirectorPolicy.Phase.SUSPENDED) {
                resumeIfPursuitAvailable(server, encounter, now);
                continue;
            }
            List<ServerPlayer> underground = encounter.pursuitPlayers(server,
                    encounter.boss == null ? this::eligible : this::eligibleBossTarget);
            if (underground.isEmpty() && encounter.phase != DirectorPolicy.Phase.RECOVERY) {
                suspend(encounter, now, "no_eligible_pursuit");
                continue;
            }
            if (encounter.phase == DirectorPolicy.Phase.WARNING) {
                if (now % 100L == 0L) playWarning(underground.get(0).serverLevel(), underground, encounter);
                if (now >= encounter.phaseUntil) {
                    boolean routeOpen = !underground.isEmpty()
                            && SpawnLocator.hasApproach(underground.get(0).serverLevel(), underground, random);
                    DirectorPolicy.Phase next = DirectorPolicy.transition(encounter.phase, now, encounter.phaseUntil,
                            !underground.isEmpty(), routeOpen, encounter.remainingBudget);
                    if (next == DirectorPolicy.Phase.SUSPENDED) {
                        suspend(encounter, now, "route_unavailable");
                    } else if (next == DirectorPolicy.Phase.RETIRED) {
                        encounter.phase = next;
                        restoreFrozenPressure(server, encounter);
                        retire(server, encounter, iterator, now);
                    } else {
                        encounter.phase = next;
                        outcome(encounter, now, "director.phase", "surge", "warning_complete");
                        encounter.phaseUntil = now + (encounter.debug == null ? encounter.profile.surgeTicks()
                                : encounter.debug.surgeTicks(encounter.profile));
                        encounter.lastPacketAt = -1L;
                    }
                }
                continue;
            }
            if (encounter.phase == DirectorPolicy.Phase.SURGE) {
                DirectorPolicy.Phase next = DirectorPolicy.transition(encounter.phase, now, encounter.phaseUntil,
                        !underground.isEmpty(), true,
                        encounter.remainingBudget);
                if (next == DirectorPolicy.Phase.RECOVERY) {
                    beginRecovery(server, encounter, now);
                    continue;
                }
                ServerPlayer routeTarget = underground.get(0);
                List<ServerPlayer> localParty = groups(players.stream()
                        .filter(encounter.boss == null ? this::eligible : this::eligibleBossTarget)
                        .filter(player -> player.level() == routeTarget.level()).toList()).stream()
                        .filter(group -> group.contains(routeTarget)).findFirst().orElse(underground);
                DirectorPolicy.PopulationLimits limits = DirectorPolicy.scaleForPlayers(encounter.profile,
                        localParty.size(), DirectorConfig.GLOBAL_DIRECTOR_CAP.get());
                int currentCap = limits.budget();
                encounter.remainingBudget = Math.min(encounter.remainingBudget,
                        Math.max(0, currentCap - encounter.spentBudget));
                int activeLimit = Math.max(1, limits.activeTarget());
                int active = activeNear(server, localParty);
                int interval = DirectorPolicy.packetInterval(encounter.profile.packetIntervalTicks(),
                        healthRatio(localParty), DISTRESS_HEALTH,
                        averageInjuryRelief(localParty, DirectorSavedData.get(server)));
                if (encounter.packetWarningScope != null && !warnedFor(encounter, routeTarget)) invalidatePacketScope(encounter);
                if (encounter.packetNeedsFreshLead) {
                    encounter.packetNeedsFreshLead = false;
                    encounter.packetTelegraphUntil = EncounterPersistencePolicy.deadlineAfter(now, DirectorPolicy.PACKET_TELEGRAPH_TICKS);
                    playEcologySound(routeTarget.serverLevel(), encounter.packetTelegraphPosition, encounter);
                }
                if (encounter.packetTelegraphUntil >= 0L) {
                    playPacketTelegraph(routeTarget.serverLevel(), underground, encounter, now);
                    if (encounter.packetTelegraphUntil >= 0L && warnedFor(encounter, routeTarget)
                            && DirectorPolicy.packetTelegraphComplete(now, encounter.packetTelegraphUntil)) {
                        if (!encounter.packetNoticeSent) {
                            invalidatePacketScope(encounter);
                            continue;
                        }
                        if (!encounter.packetTelegraphContinuation) {
                            encounter.queuedSpawns = DirectorPolicy.packetSize(active, activeLimit, localParty.size());
                            encounter.heavySpawnedInPacket = false;
                            encounter.packetCounts.clear();
                            encounter.lastPacketAt = now;
                        }
                        completePacketTelegraph(encounter);
                    }
                } else if ((encounter.lastPacketAt < 0L || now - encounter.lastPacketAt >= interval)
                        && active < activeLimit && encounter.queuedSpawns == 0) {
                    if (!beginPacketTelegraph(underground.get(0).serverLevel(), underground, encounter, now, false)) {
                        suspend(encounter, now, "warned_approach_unavailable");
                    }
                }
                continue;
            }
            if (encounter.phase == DirectorPolicy.Phase.RECOVERY && encounter.boss != null && now % 20 == 0
                    && bossNear(server, players)) {
                encounter.phaseUntil = now + BossPolicy.RECOVERY;
            }
            if (encounter.phase == DirectorPolicy.Phase.RECOVERY
                    && DirectorPolicy.transition(encounter.phase, now, encounter.phaseUntil,
                    !underground.isEmpty(), true, 0) == DirectorPolicy.Phase.RETIRED) {
                retire(server, encounter, iterator, now);
            }
        }
        localityChildren.forEach(child -> encounters.put(child.id, child));
    }

    private boolean splitSeparatedEncounter(MinecraftServer server, Encounter encounter, List<ServerPlayer> players,
                                            long now, List<Encounter> children) {
        if (players.size() != encounter.participants.size()) {
            encounter.localitySeparatedSince = -1L;
            return false;
        }
        List<List<ServerPlayer>> localGroups = groups(players);
        if (localGroups.size() <= 1) {
            encounter.localitySeparatedSince = -1L;
            return false;
        }
        if (encounter.localitySeparatedSince < 0L) {
            encounter.localitySeparatedSince = now;
            return false;
        }
        if (now - encounter.localitySeparatedSince < DirectorConfig.LOCALITY_GRACE_SECONDS.get() * 20L) return false;

        List<List<UUID>> participants = localGroups.stream()
                .map(group -> group.stream().map(ServerPlayer::getUUID).sorted().toList()).toList();
        List<Integer> weights = participants.stream().map(List::size).toList();
        var budget = DirectorPolicy.splitBudget(encounter.remainingBudget, encounter.spentBudget,
                weights, encounter.profile.budgetPerPlayer());
        List<Map<ResourceLocation, Integer>> counts = SpeciesCounts.partition(encounter.encounterCounts, weights);
        for (int index = 0; index < participants.size(); index++) {
            Encounter child = Encounter.split(encounter, participants.get(index), budget.remaining()[index], budget.spent()[index]);
            child.encounterCounts.putAll(counts.get(index));
            children.add(child);
            child.participants.forEach(player -> participantEncounter.put(player, child.id));
        }
        // Existing lineages retain their prepaid family account; unbound legacy mobs may not debit an arbitrary child.
        DirectorPolicy.detachEncounterOwners(mobEncounter, Set.of(encounter.id));
        if (PlaytestDiagnostics.LOG.enabled("director")) PlaytestDiagnostics.LOG.debug("director", "director.split", com.goodcontent.depthscaledcaveencounters.diagnostics.PlaytestLog.Context.server("", now),
                "split", "locality_separated", () -> com.goodcontent.depthscaledcaveencounters.diagnostics.PlaytestLog.fields(
                    "encounter", encounter.id, "family", encounter.family, "children", participants.size(),
                    "remaining_budget", encounter.remainingBudget, "spent_budget", encounter.spentBudget));
        return true;
    }

    private void mergeRejoinedEncounters(MinecraftServer server, long now) {
        Map<UUID, List<Encounter>> byFamily = new HashMap<>();
        encounters.values().forEach(encounter -> byFamily.computeIfAbsent(encounter.family, ignored -> new ArrayList<>()).add(encounter));
        for (List<Encounter> family : byFamily.values()) {
            if (family.size() < 2) continue;
            List<ServerPlayer> players = family.stream().flatMap(encounter -> encounter.players(server).stream()).toList();
            int participantCount = family.stream().mapToInt(encounter -> encounter.participants.size()).sum();
            if (players.size() != participantCount || groups(players).size() != 1) continue;
            Encounter merged = Encounter.merge(family, now);
            DirectorPolicy.detachEncounterOwners(mobEncounter, family.stream().map(encounter -> encounter.id)
                    .collect(java.util.stream.Collectors.toSet()));
            family.forEach(encounter -> encounters.remove(encounter.id));
            encounters.put(merged.id, merged);
            merged.participants.forEach(player -> participantEncounter.put(player, merged.id));
            if (PlaytestDiagnostics.LOG.enabled("director")) PlaytestDiagnostics.LOG.debug("director", "director.merge", com.goodcontent.depthscaledcaveencounters.diagnostics.PlaytestLog.Context.server("", now),
                    "merged", "locality_rejoined", () -> com.goodcontent.depthscaledcaveencounters.diagnostics.PlaytestLog.fields(
                        "encounter", merged.id, "family", merged.family, "parents", family.size(),
                        "remaining_budget", merged.remainingBudget, "spent_budget", merged.spentBudget));
        }
    }

    private void processSpawnQueue(MinecraftServer server, long now) {
        int allowance = admissionAllowance(server);
        if (allowance <= 0 || encounters.isEmpty()) return;
        List<Encounter> active = encounters.values().stream()
                .filter(encounter -> encounter.phase == DirectorPolicy.Phase.SURGE
                        && (encounter.debug == null || !encounter.debug.paused())
                        && encounter.packetTelegraphUntil < 0L
                        && encounter.queuedSpawns > 0 && encounter.remainingBudget > 0)
                .toList();
        if (active.isEmpty()) return;
        for (int attempt = 0; attempt < allowance; attempt++) {
            if (admissionAllowance(server) <= 0) break;
            Encounter encounter = active.get(DirectorPolicy.roundRobinIndex(roundRobinOffset, attempt, active.size()));
            List<ServerPlayer> players = encounter.pursuitPlayers(server,
                    encounter.boss == null ? this::eligible : this::eligibleBossTarget);
            if (players.isEmpty() || encounter.queuedSpawns <= 0 || encounter.packetTelegraphUntil >= 0L) continue;
            if (!warnedFor(encounter, players.get(0)) || encounter.packetNeedsFreshLead) {
                invalidatePacketScope(encounter);
                continue;
            }
            if (encounter.boss != null && activeNear(server, players) != 0) continue;
            if (encounter.boss == null && bossNear(server, players)) {
                beginRecovery(server, encounter, now);
                continue;
            }
            BlockPos warnedApproach = encounter.packetTelegraphPosition;
            int warnedSector = encounter.packetTelegraphSector;
            if (warnedApproach == null) {
                encounter.queuedSpawns = 0;
                continue;
            }
            ServerPlayer routeTarget = players.get(0);
            ServerLevel level = routeTarget.serverLevel();
            var scope = encounter.packetWarningScope;
            SpawnLocator.SpawnResult result = DirectorLineages.ownedBy(encounter.id, encounter.family, () ->
                    SpawnLocator.spawnAt(level, players,
                            encounter.blend == null ? null : encounter.blend.fallback(), encounter.depth, random, warnedApproach,
                            !encounter.heavySpawnedInPacket && !DirectorLineages.hasHeavy(server, encounter.family),
                            encounter.remainingBudget, entry -> BossPolicy.accepts(encounter.boss, entry)
                                    && entry.allowsPacketCount(
                                    selectedQuota(encounter.packetCounts, entry.entity()))
                                    && entry.allowsEncounterCount(
                                    selectedQuota(encounter.encounterCounts, entry.entity()),
                                    encounter.participants.size()), DirectorLineages.rootAuthority(),
                            position -> encounter.packetWarningScope == scope && warnedFor(encounter, routeTarget)
                                    && eligibleCorridor(level, encounter, routeTarget, position)));
            encounter.queuedSpawns = Math.max(0, encounter.queuedSpawns - 1);
            if (!result.spawned()) {
                // The warned corridor did not admit this selected mob. Cancel before direction changes.
                encounter.lastFailure = "warned_approach_rejected";
                encounter.queuedSpawns = 0;
                cancelPacketTelegraph(encounter);
                outcome(encounter, now, "director.spawn_packet", "cancelled", "warned_approach_rejected");
                continue;
            }
            encounter.nextSector = DirectorPolicy.nextSectorAfterSpawn(warnedSector,
                    encounter.profile.maximizeDirections(), true);
            registerMob(result.mob());
            mobEncounter.put(result.mob().getUUID(), encounter.id);
            if (result.role().exclusive()) encounter.heavySpawnedInPacket = true;
            if (result.entity() != null) {
                encounter.packetCounts.merge(result.entity(), 1, Integer::sum);
                encounter.encounterCounts.merge(result.entity(), 1, Integer::sum);
            }
            // RootAdmission prepaid base + lineage cost before native finalization;
            // successful roots are already charged and must not be charged twice.
            if (PlaytestDiagnostics.LOG.enabled("director")) PlaytestDiagnostics.LOG.debug("director", "director.spawn", com.goodcontent.depthscaledcaveencounters.diagnostics.PlaytestLog.Context.server("", now),
                    "inserted", "native_admission", () -> com.goodcontent.depthscaledcaveencounters.diagnostics.PlaytestLog.fields(
                        "encounter", encounter.id, "family", encounter.family, "remaining_budget", encounter.remainingBudget));
            encounter.lastFailure = "none";
            encounter.lastSpawnHabitat = result.mob().getPersistentData().getString("DepthDirectorSpawnHabitat");
            if (encounter.boss != null) {
                DirectorSavedData data = DirectorSavedData.get(server);
                encounter.participants.forEach(id -> track(data, id).bossSpawned(now));
                beginRecovery(server, encounter, now);
            } else if (encounter.queuedSpawns > 0) {
                if (!beginPacketTelegraph(players.get(0).serverLevel(), players, encounter, now, true)) {
                    suspend(encounter, now, "warned_approach_unavailable");
                }
            }
        }
        roundRobinOffset = DirectorPolicy.nextRoundRobinOffset(roundRobinOffset, active.size());
    }

    private static int selectedQuota(Map<ResourceLocation, Integer> counts, ResourceLocation selected) {
        return RootReplacementAttempt.quotaCount(selected.toString(), id -> {
            for (var entry : counts.entrySet()) if (entry.getKey().toString().equals(id)) return entry.getValue();
            return 0;
        });
    }

    private void playWarning(ServerLevel level, List<ServerPlayer> players, Encounter encounter) {
        if (encounter.boss != null) {
            SoundEvent cue = ForgeRegistries.SOUND_EVENTS.getValue(BossPolicy.warning(encounter.boss));
            if (cue != null) for (ServerPlayer player : players) {
                player.playNotifySound(cue, SoundSource.HOSTILE, 1F, 0.85F);
                WarningAdmission.publish(player, encounter.id, player.blockPosition());
            }
            return;
        }
        List<ResourceLocation> sounds = encounter.blend == null ? List.of(new ResourceLocation("minecraft", "entity.zombie.ambient"))
                : encounter.blend.warningSounds(random);
        if (sounds.isEmpty()) return;
        SpawnLocator.approach(level, players, random).ifPresent(position -> {
            SoundEvent sound = ForgeRegistries.SOUND_EVENTS.getValue(sounds.get(random.nextInt(sounds.size())));
            if (sound != null) {
                level.playSound(null, position, sound, SoundSource.HOSTILE, 0.75F, 0.85F + random.nextFloat() * 0.25F);
                for (ServerPlayer player : players) if(player.position().distanceToSqr(net.minecraft.world.phys.Vec3.atCenterOf(position)) < 16 * 16)
                    WarningAdmission.publish(player, encounter.id, position);
            }
        });
    }

    private boolean beginPacketTelegraph(ServerLevel level, List<ServerPlayer> players, Encounter encounter, long now,
                                         boolean continuation) {
        cancelPacketTelegraph(encounter);
        int sector = encounter.profile.maximizeDirections() ? encounter.nextSector & 7 : -1;
        ServerPlayer routeTarget = players.get(0);
        return SpawnLocator.approach(level, players, random, sector,
                position -> eligibleCorridor(level, encounter, routeTarget, position)).map(position -> {
            encounter.packetTelegraphPosition = position;
            encounter.packetTelegraphSector = sector;
            encounter.packetTelegraphContinuation = continuation;
            encounter.packetWarningScope = EncounterPersistencePolicy.warningScope(players.get(0).getUUID(), level.dimension().location());
            encounter.packetTelegraphUntil = EncounterPersistencePolicy.deadlineAfter(now, DirectorPolicy.PACKET_TELEGRAPH_TICKS);
            playEcologySound(level, position, encounter);
            playPacketTelegraph(level, players, encounter, now);
            return true;
        }).orElse(false);
    }

    private void playPacketTelegraph(ServerLevel level, List<ServerPlayer> players, Encounter encounter, long now) {
        BlockPos approach = encounter.packetTelegraphPosition;
        if (approach == null || encounter.packetTelegraphUntil < 0L) return;
        if ((encounter.packetTelegraphUntil - now) % 10L == 0L) {
            level.playSound(null, approach, net.minecraft.sounds.SoundEvents.RAVAGER_STEP,
                    SoundSource.HOSTILE, 1.15F, 0.55F);
        }
        if (now % 4L == 0L) {
            BlockParticleOption debris = new BlockParticleOption(ParticleTypes.FALLING_DUST,
                    Blocks.STONE.defaultBlockState());
            for (ServerPlayer player : players) {
                if(level.sendParticles(player, debris, true, player.getX(), player.getY() + 2.2,
                        player.getZ(), 3, 1.4, 0.25, 1.4, 0.02)) {
                    if (!encounter.packetNoticeSent) {
                        encounter.packetNoticeSent = true;
                        encounter.packetTelegraphUntil = Math.max(encounter.packetTelegraphUntil,
                                EncounterPersistencePolicy.deadlineAfter(now, DirectorPolicy.PACKET_TELEGRAPH_TICKS));
                    }
                    WarningAdmission.publish(player, encounter.id, approach);
                }
            }
        }
    }

    private void playEcologySound(ServerLevel level, BlockPos position, Encounter encounter) {
        List<ResourceLocation> sounds = encounter.boss != null ? List.of(BossPolicy.warning(encounter.boss))
                : encounter.blend == null ? List.of(new ResourceLocation("minecraft", "entity.zombie.ambient"))
                : encounter.blend.warningSounds(random);
        if (sounds.isEmpty()) return;
        SoundEvent sound = ForgeRegistries.SOUND_EVENTS.getValue(sounds.get(random.nextInt(sounds.size())));
        if (sound != null) level.playSound(null, position, sound, SoundSource.HOSTILE,
                0.9F, 0.75F + random.nextFloat() * 0.15F);
    }

    private boolean eligibleCorridor(ServerLevel level, Encounter encounter, ServerPlayer routeTarget, BlockPos position) {
        if (routeTarget.serverLevel() != level || level.getServer().getPlayerList().getPlayer(routeTarget.getUUID()) != routeTarget
                || !(encounter.boss == null ? eligible(routeTarget) : eligibleBossTarget(routeTarget))) return false;
        List<ServerPlayer> observers = encounter.players(level.getServer()).stream()
                .filter(player -> player.serverLevel() == level && eligible(player)).toList();
        return DirectorPolicy.packetRange(position, routeTarget.position(), observers.stream().map(ServerPlayer::position).toList(),
                DirectorConfig.SPAWN_MINIMUM_RADIUS.get(), DirectorConfig.SPAWN_MAXIMUM_RADIUS.get())
                && !SpawnLocator.visibleToAny(level, position, observers);
    }

    private static void cancelPacketTelegraph(Encounter encounter) {
        encounter.packetTelegraphUntil = -1L;
        encounter.packetTelegraphPosition = null;
        encounter.packetTelegraphSector = -1;
        encounter.packetTelegraphContinuation = false;
        encounter.packetWarningScope = null;
        encounter.packetNeedsFreshLead = false;
        encounter.packetNoticeSent = false;
    }

    private static boolean warnedFor(Encounter encounter, ServerPlayer target) {
        return encounter.packetWarningScope != null && encounter.packetWarningScope.matches(
                target.getUUID(), target.serverLevel().dimension().location());
    }

    private static void invalidatePacketScope(Encounter encounter) {
        encounter.queuedSpawns = 0;
        encounter.lastPacketAt = -1L;
        cancelPacketTelegraph(encounter);
    }

    private static void completePacketTelegraph(Encounter encounter) {
        encounter.packetTelegraphUntil = -1L;
        encounter.packetTelegraphContinuation = false;
    }

    private void suspend(Encounter encounter, long now, String reason) {
        if (encounter.phase == DirectorPolicy.Phase.SUSPENDED && !java.util.Objects.equals(reason, encounter.suspensionReason))
            outcome(encounter, now, "director.suspension_reason", "changed", reason);
        encounter.suspensionReason = reason;
        encounter.lastFailure = reason;
        if (encounter.phase == DirectorPolicy.Phase.SUSPENDED) return;
        encounter.suspendedPhase = encounter.phase;
        encounter.suspendedTicks = Math.max(0L, encounter.phaseUntil - now);
        encounter.phase = DirectorPolicy.Phase.SUSPENDED;
        if ("route_unavailable".equals(reason) || "warned_approach_unavailable".equals(reason)) {
            encounter.lastApproachTarget = encounter.pursuitTarget;
            encounter.nextApproachProbe = EncounterPersistencePolicy.nextApproachProbe(now);
        }
        if (PlaytestDiagnostics.LOG.enabled("director"))
            com.goodcontent.depthscaledcaveencounters.diagnostics.FeatureTelemetry.suspended(PlaytestDiagnostics.LOG,
                    com.goodcontent.depthscaledcaveencounters.diagnostics.PlaytestLog.Context.server("", now), encounter.id, encounter.family, reason);
        encounter.queuedSpawns = 0;
        cancelPacketTelegraph(encounter);
    }

    private boolean resumeIfPursuitAvailable(MinecraftServer server, Encounter encounter, long now) {
        List<ServerPlayer> pursuit = encounter.pursuitPlayers(server, this::eligible);
        if (pursuit.isEmpty()) {
            if (!"no_eligible_pursuit".equals(encounter.suspensionReason))
                outcome(encounter, now, "director.suspension_reason", "changed", "no_eligible_pursuit");
            encounter.suspensionReason = "no_eligible_pursuit";
            encounter.lastFailure = encounter.suspensionReason;
            return false;
        }
        var routeTarget = pursuit.get(0);
        var routeLevel = routeTarget.serverLevel().dimension();
        boolean targetChanged = !routeTarget.getUUID().equals(encounter.lastApproachTarget)
                || encounter.lastApproachLevel != null && encounter.lastApproachLevel != routeLevel;
        if (!EncounterPersistencePolicy.shouldProbeApproach(now, encounter.nextApproachProbe, targetChanged)) return false;
        encounter.lastApproachTarget = routeTarget.getUUID();
        encounter.lastApproachLevel = routeLevel;
        encounter.nextApproachProbe = EncounterPersistencePolicy.nextApproachProbe(now);
        if (!SpawnLocator.hasApproach(routeTarget.serverLevel(), pursuit, random)) {
            if (!"route_unavailable".equals(encounter.suspensionReason))
                outcome(encounter, now, "director.suspension_reason", "changed", "route_unavailable");
            encounter.suspensionReason = "route_unavailable";
            encounter.lastFailure = encounter.suspensionReason;
            return false;
        }
        finishResumption(encounter, now, "pursuit_available");
        return true;
    }

    private static void finishResumption(Encounter encounter, long now, String reason) {
        encounter.phase = encounter.suspendedPhase;
        encounter.phaseUntil = EncounterPersistencePolicy.deadlineAfter(now, encounter.suspendedTicks);
        encounter.suspendedTicks = 0L;
        encounter.nextApproachProbe = 0L;
        encounter.suspensionReason = "none";
        outcome(encounter, now, "director.phase", "resumed", reason);
    }

    private void beginRecovery(MinecraftServer server, Encounter encounter, long now) {
        encounter.phase = DirectorPolicy.Phase.RECOVERY;
        outcome(encounter, now, "director.phase", "recovery", "surge_complete");
        encounter.queuedSpawns = DirectorPolicy.queuedWorkAfterTransition(encounter.queuedSpawns, encounter.phase);
        cancelPacketTelegraph(encounter);
        encounter.phaseUntil = now + encounter.profile.recoveryTicks();
        DirectorSavedData data = DirectorSavedData.get(server);
        encounter.participants.forEach(player -> {
            DirectorSavedData.Track track = track(data, player);
            track.recoveryUntil(encounter.phaseUntil);
            if (encounter.boss == null && encounter.spentBudget > 0) track.completedSurge();
        });
    }

    private void restoreFrozenPressure(MinecraftServer server, Encounter encounter) {
        DirectorSavedData data = DirectorSavedData.get(server);
        encounter.participants.forEach(player -> {
            DirectorSavedData.Track track = track(data, player);
            track.pressure(0.90);
            track.probeFailures(3);
        });
    }

    private static void outcome(Encounter encounter, long nativeTick, String event, String result, String reason) {
        var log = PlaytestDiagnostics.LOG;
        if (log.enabled("director")) log.debug("director", event,
                com.goodcontent.depthscaledcaveencounters.diagnostics.PlaytestLog.Context.server("", nativeTick), result, reason,
                () -> com.goodcontent.depthscaledcaveencounters.diagnostics.PlaytestLog.fields("encounter", encounter.id, "family", encounter.family, "phase", encounter.phase));
    }

    private void retire(MinecraftServer server, Encounter encounter, Iterator<Encounter> iterator, long now) {
        if (encounter.debug != null) {
            encounter.participants.forEach(debugRuns::remove);
            DirectorLineages.discardDebug(server, encounter.id);
        }
        encounter.participants.forEach(player -> participantEncounter.remove(player, encounter.id));
        // The mobs remain ordinary hostile entities after the encounter ends; stop
        // attributing newly loaded or missing entities to the retired encounter.
        mobEncounter.entrySet().removeIf(entry -> entry.getValue().equals(encounter.id));
        iterator.remove();
        outcome(encounter, now, "director.encounter", "retired", "encounter_complete");
    }

    private void cleanupMobs(MinecraftServer server) {
        directorMobs.removeIf(id -> {
            Entity entity = findEntity(server, id);
            if (!(entity instanceof Mob mob)) { mobEncounter.remove(id); return true; }
            DirectorLineages.observe(mob);
            SpawnLocator.restoreDirectorMob(mob);
            return false;
        });
    }

    private static Entity findEntity(MinecraftServer server, UUID id) {
        for (ServerLevel level : server.getAllLevels()) {
            Entity entity = level.getEntity(id);
            if (entity != null) return entity;
        }
        return null;
    }

    private int activeNear(MinecraftServer server, List<ServerPlayer> players) {
        if (players.isEmpty()) return 0;
        int count = 0;
        for (UUID id : directorMobs) {
            Entity entity = findEntity(server, id);
            if (entity == null) continue;
            if (players.stream().anyMatch(player -> player.level() == entity.level() && player.distanceToSqr(entity) <= 96.0 * 96.0)) count++;
        }
        return count;
    }

    private boolean eligibleBossTarget(ServerPlayer player) {
        return player.level().dimension() == Level.OVERWORLD && eligible(player) && depth(player) >= BossPolicy.MIN_DEPTH;
    }

    private boolean bossNear(MinecraftServer server, List<ServerPlayer> players) {
        for (UUID id : directorMobs) {
            Entity entity = findEntity(server, id);
            if (entity == null || !entity.isAlive() || !BossPolicy.isBoss(ForgeRegistries.ENTITY_TYPES.getKey(entity.getType()))) continue;
            for (ServerPlayer player : players)
                if (player.level() == entity.level() && player.distanceToSqr(entity) <= 96.0 * 96.0) return true;
        }
        return false;
    }

    private boolean eligible(ServerPlayer player) {
        GameType mode = player.gameMode.getGameModeForPlayer();
        return player.isAlive() && !player.isSpectator() && (mode == GameType.SURVIVAL || mode == GameType.ADVENTURE)
                && FixedBreachEligibility.allows(player.serverLevel().dimensionType().natural(),
                player.serverLevel().dimension().location(), fixedBreachAuthorized.contains(player.getUUID()))
                && DepthMath.isControlled(player.blockPosition().getY(),
                controlCeiling(player.serverLevel(), player.blockPosition()));
    }

    private double depth(ServerPlayer player) {
        ServerLevel level = player.serverLevel();
        return DepthMath.depthFactor(player.blockPosition().getY(),
                controlCeiling(level, player.blockPosition()), level.getMinBuildHeight());
    }

    static int controlCeiling(ServerLevel level, BlockPos position) {
        return controlCeiling(level, position, DirectorConfig.SURFACE_RESERVE_DEPTH.get());
    }

    static int controlCeiling(ServerLevel level, BlockPos position, int reserveDepth) {
        int surfaceY = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                position.getX(), position.getZ());
        return DepthMath.controlCeiling(surfaceY, reserveDepth);
    }

    private void updateInjuryRelief(MinecraftServer server) {
        DirectorSavedData data = DirectorSavedData.get(server);
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            track(data, player.getUUID()).observeInjuries(InjuryCompat.activeMaimCount(player),
                    DirectorConfig.INJURY_RELIEF_DECAY_SECONDS.get());
        }
    }

    private double averageInjuryRelief(Collection<ServerPlayer> players, DirectorSavedData data) {
        return players.stream().mapToDouble(player -> track(data, player.getUUID()).injuryRelief()).average().orElse(0.0);
    }

    private static double healthRatio(Collection<ServerPlayer> players) {
        double health = 0.0;
        double maximum = 0.0;
        for (ServerPlayer player : players) {
            health += Math.max(0.0, InjuryCompat.semanticHealth(player));
            maximum += Math.max(1.0, player.getMaxHealth());
        }
        return maximum <= 0.0 ? 0.0 : health / maximum;
    }

    private static Vec3 center(List<ServerPlayer> players) {
        double x = 0.0, y = 0.0, z = 0.0;
        for (ServerPlayer player : players) { x += player.getX(); y += player.getY(); z += player.getZ(); }
        return new Vec3(x / players.size(), y / players.size(), z / players.size());
    }

    static List<List<ServerPlayer>> groups(List<ServerPlayer> players) {
        List<List<ServerPlayer>> result = new ArrayList<>();
        Set<UUID> remaining = new HashSet<>();
        players.forEach(player -> remaining.add(player.getUUID()));
        Map<UUID, ServerPlayer> byId = new HashMap<>();
        players.forEach(player -> byId.put(player.getUUID(), player));
        double radiusSquared = DirectorConfig.GROUP_RADIUS.get() * DirectorConfig.GROUP_RADIUS.get();
        while (!remaining.isEmpty()) {
            UUID seed = remaining.iterator().next();
            remaining.remove(seed);
            List<ServerPlayer> group = new ArrayList<>();
            List<UUID> frontier = new ArrayList<>(List.of(seed));
            while (!frontier.isEmpty()) {
                UUID id = frontier.remove(frontier.size() - 1);
                ServerPlayer player = byId.get(id);
                group.add(player);
                List<UUID> connected = remaining.stream().filter(other -> {
                    ServerPlayer candidate = byId.get(other);
                    return candidate.level() == player.level() && candidate.distanceToSqr(player) <= radiusSquared;
                }).toList();
                connected.forEach(remaining::remove);
                frontier.addAll(connected);
            }
            result.add(group);
        }
        result.sort(Comparator.comparing(group -> group.get(0).getUUID()));
        return result;
    }

    private static String format(double value) { return String.format(java.util.Locale.ROOT, "%.3f", value); }

    private static final class Encounter {
        private final UUID id;
        private final UUID family;
        private final List<UUID> participants;
        private UUID pursuitTarget;
        private final EncounterEcology blend;
        private ResourceLocation boss;
        private DirectorDebugRun debug;
        private final double depth;
        private final DirectorPolicy.Profile profile;
        private String lastSpawnHabitat = "none";
        private DirectorPolicy.Phase phase = DirectorPolicy.Phase.WARNING;
        private long phaseUntil;
        private long lastPacketAt = -1L;
        private int remainingBudget;
        private int spentBudget;
        private int queuedSpawns;
        private int nextSector;
        private boolean heavySpawnedInPacket;
        private long packetTelegraphUntil = -1L;
        private BlockPos packetTelegraphPosition;
        private int packetTelegraphSector = -1;
        private boolean packetTelegraphContinuation;
        private EncounterPersistencePolicy.WarningScope packetWarningScope;
        private boolean packetNeedsFreshLead;
        private boolean packetNoticeSent;
        private long localitySeparatedSince = -1L;
        private DirectorPolicy.Phase suspendedPhase = DirectorPolicy.Phase.WARNING;
        private long suspendedTicks;
        private long nextApproachProbe;
        private UUID lastApproachTarget;
        private net.minecraft.resources.ResourceKey<Level> lastApproachLevel;
        private String suspensionReason = "none";
        private String lastFailure = "none";
        private final Map<ResourceLocation, Integer> packetCounts = new HashMap<>();
        private final Map<ResourceLocation, Integer> encounterCounts = new HashMap<>();

        private Encounter(UUID id, List<UUID> participants, EncounterEcology blend, double depth,
                          DirectorPolicy.Profile profile, long phaseUntil) {
            this.id = id;
            this.family = id;
            this.participants = new ArrayList<>(participants);
            this.pursuitTarget = this.participants.stream().min(UUID::compareTo).orElse(null);
            this.blend = blend;
            this.depth = depth;
            this.profile = profile;
            this.phaseUntil = phaseUntil;
            this.remainingBudget = profile.budgetPerPlayer() * participants.size();
        }

        private Encounter(UUID id, UUID family, List<UUID> participants, EncounterEcology blend, double depth,
                          DirectorPolicy.Profile profile, long phaseUntil, int remainingBudget, int spentBudget) {
            this.id = id;
            this.family = family;
            this.participants = new ArrayList<>(participants);
            this.pursuitTarget = this.participants.stream().min(UUID::compareTo).orElse(null);
            this.blend = blend;
            this.depth = depth;
            this.profile = profile;
            this.phaseUntil = phaseUntil;
            this.remainingBudget = Math.max(0, remainingBudget);
            this.spentBudget = Math.max(0, spentBudget);
        }

        private static Encounter split(Encounter parent, List<UUID> participants, int remainingBudget, int spentBudget) {
            Encounter child = new Encounter(UUID.randomUUID(), parent.family, participants, parent.blend, parent.depth,
                    parent.profile, parent.phaseUntil, remainingBudget, spentBudget);
            child.phase = parent.phase;
            child.lastPacketAt = parent.lastPacketAt;
            child.nextSector = parent.nextSector;
            child.suspendedPhase = parent.suspendedPhase;
            child.suspendedTicks = parent.suspendedTicks;
            child.suspensionReason = parent.suspensionReason;
            child.lastFailure = parent.lastFailure;
            child.lastSpawnHabitat = parent.lastSpawnHabitat;
            child.packetCounts.putAll(parent.packetCounts);
            child.heavySpawnedInPacket = parent.heavySpawnedInPacket;
            child.pursuitTarget = participants.contains(parent.pursuitTarget) ? parent.pursuitTarget : child.pursuitTarget;
            return child;
        }

        private static Encounter merge(List<Encounter> family, long now) {
            Encounter template = family.get(0);
            List<UUID> participants = family.stream().flatMap(encounter -> encounter.participants.stream()).sorted().toList();
            int remaining = family.stream().mapToInt(encounter -> encounter.remainingBudget).sum();
            int spent = family.stream().mapToInt(encounter -> encounter.spentBudget).sum();
            var lifecycle = EncounterPersistencePolicy.mergeLifecycle(family.stream()
                    .map(encounter -> new EncounterPersistencePolicy.Lifecycle(encounter.phase, encounter.phaseUntil,
                            encounter.suspendedPhase, encounter.suspendedTicks, encounter.suspensionReason)).toList(), now);
            double depth = family.stream().mapToDouble(encounter -> encounter.depth * encounter.participants.size()).sum()
                    / Math.max(1, participants.size());
            Encounter merged = new Encounter(UUID.randomUUID(), template.family, participants, template.blend, depth,
                    template.profile, lifecycle.deadline(), remaining, spent);
            merged.phase = lifecycle.phase();
            merged.lastPacketAt = family.stream().mapToLong(encounter -> encounter.lastPacketAt).max().orElse(-1L);
            merged.nextSector = family.stream().mapToInt(encounter -> encounter.nextSector).min().orElse(0);
            merged.heavySpawnedInPacket = family.stream().anyMatch(encounter -> encounter.heavySpawnedInPacket);
            merged.suspendedPhase = lifecycle.suspended();
            merged.suspendedTicks = lifecycle.remaining();
            merged.suspensionReason = lifecycle.reason();
            merged.lastFailure = family.stream().map(encounter -> encounter.lastFailure)
                    .filter(reason -> !"none".equals(reason)).findFirst().orElse("none");
            merged.pursuitTarget = family.stream().map(encounter -> encounter.pursuitTarget)
                    .filter(participants::contains).min(UUID::compareTo).orElse(merged.pursuitTarget);
            family.forEach(encounter -> {
                encounter.encounterCounts.forEach((entity, count) -> merged.encounterCounts.merge(entity, count, Math::addExact));
                encounter.packetCounts.forEach((entity, count) -> merged.packetCounts.merge(entity, count, Math::max));
            });
            merged.lastSpawnHabitat = template.lastSpawnHabitat;
            return merged;
        }

        private List<ServerPlayer> players(MinecraftServer server) {
            return participants.stream().map(server.getPlayerList()::getPlayer).filter(java.util.Objects::nonNull).toList();
        }

        private List<ServerPlayer> pursuitPlayers(MinecraftServer server, Predicate<ServerPlayer> eligible) {
            List<ServerPlayer> available = participants.stream()
                    .map(server.getPlayerList()::getPlayer)
                    .filter(java.util.Objects::nonNull)
                    .filter(eligible)
                    .toList();
            pursuitTarget = DirectorPolicy.pursuitTarget(pursuitTarget, participants,
                    available.stream().map(ServerPlayer::getUUID).toList());
            if (pursuitTarget == null) return List.of();
            return available.stream().filter(player -> player.getUUID().equals(pursuitTarget)).toList();
        }

        private void replacePursuitTarget() {
            if (pursuitTarget == null || !participants.contains(pursuitTarget)) {
                pursuitTarget = participants.stream().min(UUID::compareTo).orElse(null);
            }
        }
    }

    private static DirectorPolicy.Profile profile(EncounterEcology blend, double depth, RandomSource random) {
        return DirectorPolicy.scaleProfile(blend == null ? DirectorPolicy.nativeSpec() : blend.spec(), depth, random.nextDouble());
    }
}
