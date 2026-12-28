package com.goodcontent.depthscaledcaveencounters;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;

final class DirectorPolicy {
    static final int NATIVE_CADENCE_MIN = 240;
    static final int NATIVE_CADENCE_MAX = 420;
    static final int NATIVE_WARNING_MIN = 10;
    static final int NATIVE_WARNING_MAX = 24;
    static final int NATIVE_SURGE_SECONDS = 90;
    static final int NATIVE_RECOVERY_SECONDS = 90;
    static final int NATIVE_DEEP_BUDGET = 64;
    static final int NATIVE_DEEP_ACTIVE = 36;
    static final int NATIVE_PACKET_INTERVAL = 100;
    static final int MAX_QUEUED_PER_PLAYER = 6;
    static final int PACKET_TELEGRAPH_TICKS = 40;

    private DirectorPolicy() {}

    static boolean nativeEntryAllowed(ResourceLocation entity, int cost, Predicate<EcologyDefinition.Entry> selectable) {
        return selectable.test(new EcologyDefinition.Entry(entity, EcologyDefinition.Role.LINE, 0.0, 1, cost, 0, 0));
    }

    private static double horizontalDistanceSquared(BlockPos floor, Vec3 position) {
        double dx = floor.getX() + 0.5 - position.x, dz = floor.getZ() + 0.5 - position.z;
        return dx * dx + dz * dz;
    }

    static boolean packetRange(BlockPos floor, Vec3 target, List<Vec3> observers, int minimum, int maximum) {
        double minSquared = minimum * (double) minimum;
        double maxRadius = Math.max(minimum, maximum);
        double targetDistance = horizontalDistanceSquared(floor, target);
        return targetDistance >= minSquared && targetDistance <= maxRadius * maxRadius
                && observers.stream().allMatch(observer -> horizontalDistanceSquared(floor, observer) >= minSquared);
    }

    static double cadenceSeconds(int minimum, int maximum, double jitter) {
        return DepthMath.lerp(minimum, maximum, jitter);
    }

    static double advancePressure(double pressure, double depth, double cadenceSeconds, boolean eligible,
                                  boolean routeSecured, boolean distressed, double averageActiveMaims,
                                  boolean recovering, boolean onSurface, int surfaceDecaySeconds) {
        if (onSurface) return DepthMath.clamp(pressure - 1.0 / Math.max(1, surfaceDecaySeconds), 0.0, 1.0);
        if (!eligible || routeSecured || distressed || recovering) return DepthMath.clamp(pressure, 0.0, 1.0);
        return DepthMath.clamp(pressure + injuryRate(averageActiveMaims) * depth / Math.max(1.0, cadenceSeconds), 0.0, 1.0);
    }

    static int routeFailures(int current, boolean probeDue, boolean routeOpen) {
        if (!probeDue) return Math.max(0, current);
        return routeOpen ? 0 : Math.max(0, current) + 1;
    }

    static Profile scaleProfile(ProfileSpec spec, double depth, double warningRoll) {
        int warningRange = Math.max(0, spec.warningMaximumSeconds - spec.warningMinimumSeconds);
        int warning = spec.warningMinimumSeconds
                + Math.min(warningRange, (int) Math.floor(DepthMath.clamp(warningRoll, 0.0, Math.nextDown(1.0)) * (warningRange + 1)));
        // Concentrate cave fights in warned surges. Extra spend does not raise concurrency or admission caps.
        int budget = (int) Math.round(1.1 * DepthMath.lerp(8, spec.deepBudgetPerPlayer, depth));
        int active = (int) Math.round(DepthMath.lerp(6, spec.deepActiveTargetPerPlayer, depth));
        return new Profile(warning * 20, spec.surgeSeconds * 20, spec.recoverySeconds * 20,
                budget, active, Math.max(1, (int) Math.round(0.9 * spec.packetIntervalTicks)), spec.maximizeDirections);
    }

    static PopulationLimits scaleForPlayers(Profile profile, int playerCount, int globalCap) {
        int players = Math.max(0, playerCount);
        return new PopulationLimits((int)Math.min(Integer.MAX_VALUE, (long)Math.max(0, profile.budgetPerPlayer) * players),
                (int)Math.min(Math.max(0, globalCap), (long)Math.max(0, profile.activeTargetPerPlayer) * players));
    }

    static int packetSize(int active, int activeTarget, int playerCount) {
        return (int)Math.max(0L, Math.min((long)activeTarget - Math.max(0, active), (long)MAX_QUEUED_PER_PLAYER * Math.max(0, playerCount)));
    }

    static int maximumSpawnRadius(int minimum, int requestedMaximum) {
        return Math.max(minimum, requestedMaximum);
    }

    static double injuryRate(double averageActiveMaims) {
        return 1.0 / (1.0 + Math.max(0.0, averageActiveMaims) / 3.0);
    }

    /** Advances the one-second injury relief signal without making treatment an encounter reset. */
    static double advanceInjuryRelief(double relief, int previousMaims, int activeMaims, int decaySeconds) {
        double observed = Math.max(0, activeMaims);
        if (observed > Math.max(0, previousMaims)) return Math.max(Math.max(0.0, relief), observed);
        return Math.max(0.0, relief) * (1.0 - 1.0 / Math.max(1, decaySeconds));
    }

    static int packetInterval(int baseTicks, double healthRatio, double distressThreshold, double averageActiveMaims) {
        double interval = Math.max(1, baseTicks) * (healthRatio < distressThreshold ? 3.0 : 1.0)
                / injuryRate(averageActiveMaims);
        return (int) Math.min(Integer.MAX_VALUE, Math.ceil(interval));
    }

    static boolean packetTelegraphComplete(long now, long telegraphUntil) {
        return telegraphUntil >= 0L && now >= telegraphUntil;
    }

    static int globalSpawnAllowance(int tickLimit, int secondLimit, int spawnedThisSecond,
                                    int globalCap, int globalPopulation) {
        return Math.max(0, Math.min(tickLimit, Math.min(secondLimit - spawnedThisSecond, globalCap - globalPopulation)));
    }

    static int roundRobinIndex(int offset, int attempt, int encounterCount) {
        return Math.floorMod(offset + attempt, Math.max(1, encounterCount));
    }

    static int nextRoundRobinOffset(int offset, int encounterCount) {
        return Math.floorMod(offset + 1, Math.max(1, encounterCount));
    }

    static int nextSectorAfterSpawn(int warnedSector, boolean maximizeDirections, boolean spawned) {
        if (!maximizeDirections || !spawned) return warnedSector;
        return Math.floorMod(warnedSector + 1, 8);
    }

    record SplitBudget(int[] remaining, int[] spent) {}

    static SplitBudget splitBudget(int remaining, int spent, List<Integer> partySizes, int budgetPerPlayer) {
        int[] spentParts = allocateConserved(spent, partySizes);
        List<Integer> room = java.util.stream.IntStream.range(0, partySizes.size()).mapToObj(index ->
                (int)Math.max(0, Math.min(Integer.MAX_VALUE, (long)Math.max(0, budgetPerPlayer) * partySizes.get(index) - spentParts[index])))
                .toList();
        int service = (int)Math.min(Math.max(0, remaining), room.stream().mapToLong(Integer::longValue).sum());
        return new SplitBudget(allocateConserved(service, room), spentParts);
    }

    static void detachEncounterOwners(java.util.Map<UUID, UUID> mobOwners, java.util.Set<UUID> retiredOwners) {
        mobOwners.values().removeIf(retiredOwners::contains);
    }

    static int[] allocateConserved(int total, List<Integer> weights) {
        int safeTotal = Math.max(0, total);
        int[] allocation = new int[weights.size()];
        long weightTotal = weights.stream().mapToLong(weight -> Math.max(0, weight)).sum();
        if (safeTotal == 0 || weightTotal == 0L) return allocation;
        long[] remainders = new long[weights.size()];
        int assigned = 0;
        for (int index = 0; index < weights.size(); index++) {
            long scaled = (long) safeTotal * Math.max(0, weights.get(index));
            allocation[index] = (int) (scaled / weightTotal);
            remainders[index] = scaled % weightTotal;
            assigned += allocation[index];
        }
        for (int unit = assigned; unit < safeTotal; unit++) {
            int selected = 0;
            for (int index = 1; index < remainders.length; index++) {
                if (remainders[index] > remainders[selected]) selected = index;
            }
            allocation[selected]++;
            remainders[selected] = -1L;
        }
        return allocation;
    }

    /** Keeps the current loaded pursuit player when possible, otherwise chooses a stable eligible participant. */
    static UUID pursuitTarget(UUID current, List<UUID> participants, List<UUID> eligible) {
        if (current != null && participants.contains(current) && eligible.contains(current)) return current;
        return eligible.stream().filter(participants::contains).min(UUID::compareTo).orElse(null);
    }

    static int queuedWorkAfterTransition(int queuedWork, Phase phase) {
        return phase == Phase.RECOVERY || phase == Phase.RETIRED
                ? 0 : Math.max(0, queuedWork);
    }

    static Phase transition(Phase phase, long now, long phaseUntil, boolean hasEligiblePlayers,
                            boolean routeOpen, int remainingBudget) {
        return switch (phase) {
            case WARNING -> now < phaseUntil ? Phase.WARNING
                    : hasEligiblePlayers && routeOpen ? Phase.SURGE : Phase.SUSPENDED;
            case SURGE -> !hasEligiblePlayers ? Phase.SUSPENDED
                    : now >= phaseUntil || remainingBudget <= 0 ? Phase.RECOVERY : Phase.SURGE;
            case RECOVERY -> now >= phaseUntil ? Phase.RETIRED : Phase.RECOVERY;
            case SUSPENDED -> Phase.SUSPENDED;
            case RETIRED -> Phase.RETIRED;
        };
    }

    static ProfileSpec nativeSpec() {
        return new ProfileSpec(NATIVE_WARNING_MIN, NATIVE_WARNING_MAX, NATIVE_SURGE_SECONDS,
                NATIVE_RECOVERY_SECONDS, NATIVE_DEEP_BUDGET, NATIVE_DEEP_ACTIVE,
                NATIVE_PACKET_INTERVAL, false);
    }

    enum Phase { WARNING, SURGE, RECOVERY, SUSPENDED, RETIRED }

    record ProfileSpec(int warningMinimumSeconds, int warningMaximumSeconds, int surgeSeconds,
                       int recoverySeconds, int deepBudgetPerPlayer, int deepActiveTargetPerPlayer,
                       int packetIntervalTicks, boolean maximizeDirections) {}

    record Profile(int warningTicks, int surgeTicks, int recoveryTicks, int budgetPerPlayer,
                   int activeTargetPerPlayer, int packetIntervalTicks, boolean maximizeDirections) {}

    record PopulationLimits(int budget, int activeTarget) {}
}
