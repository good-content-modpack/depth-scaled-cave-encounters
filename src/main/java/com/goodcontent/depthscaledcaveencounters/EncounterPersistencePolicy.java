package com.goodcontent.depthscaledcaveencounters;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;

import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.goodcontent.depthscaledcaveencounters.DirectorPolicy.Phase;

/** Validates the in-flight packet state that must survive an encounter reload. */
final class EncounterPersistencePolicy {
    private EncounterPersistencePolicy() {}

    static PacketState restorePacket(int version, long telegraphUntil, BlockPos position, int sector,
                                     boolean continuation, int queued, int maxQueued, boolean heavySpawned,
                                     Map<ResourceLocation, Integer> packetCounts,
                                     boolean packetCountsPresent,
                                     Map<ResourceLocation, Integer> encounterCounts) {
        boolean validPosition = version == 1 && position != null && sector >= -1 && sector < 8;
        boolean validTiming = telegraphUntil >= -1L && (telegraphUntil == -1L ? !continuation : continuation == (queued > 0));
        if (!validPosition || !validTiming || queued < 0 || queued > maxQueued) {
            return new PacketState(-1L, null, -1, false, 0, false, Map.of());
        }

        Map<ResourceLocation, Integer> counts = sanitizeCounts(packetCountsPresent
                ? packetCounts : queued > 0 ? encounterCounts : Map.of());
        return new PacketState(telegraphUntil, position, sector, continuation, queued, heavySpawned, counts);
    }

    static Phase parsePhase(String raw) {
        try { return Phase.valueOf(raw); }
        catch (IllegalArgumentException ignored) { return null; }
    }

    static boolean restoresLivePhase(Phase phase, Phase suspendedPhase) {
        return runningPhase(phase) || phase == Phase.SUSPENDED && runningPhase(suspendedPhase);
    }

    private static boolean runningPhase(Phase phase) {
        return phase == Phase.WARNING || phase == Phase.SURGE || phase == Phase.RECOVERY;
    }

    static long deadlineAfter(long now, long remaining) {
        remaining = Math.max(0L, remaining);
        return now > Long.MAX_VALUE - remaining ? Long.MAX_VALUE : now + remaining;
    }

    private static final long APPROACH_RETRY_TICKS = 20;

    static long nextApproachProbe(long now) { return deadlineAfter(now, APPROACH_RETRY_TICKS); }

    static boolean shouldProbeApproach(long now, long earliest, boolean targetChanged) {
        return targetChanged || now >= earliest;
    }

    record Lifecycle(Phase phase, long deadline, Phase suspended, long remaining, String reason) {
        Phase effective() { return phase == Phase.SUSPENDED ? suspended : phase; }
        long remainingAt(long now) { return phase == Phase.SUSPENDED ? remaining : Math.max(0L, deadline - now); }
    }

    static Lifecycle mergeLifecycle(List<Lifecycle> siblings, long now) {
        return siblings.stream().max(Comparator.comparingInt((Lifecycle state) -> switch (state.effective()) {
                    case WARNING -> 0;
                    case SURGE -> 1;
                    case RECOVERY -> 2;
                    default -> -1;
                }).thenComparingLong(state -> state.remainingAt(now))
                .thenComparing(state -> state.phase() != Phase.SUSPENDED)).orElseThrow();
    }

    private static Map<ResourceLocation, Integer> sanitizeCounts(Map<ResourceLocation, Integer> counts) {
        Map<ResourceLocation, Integer> sanitized = new HashMap<>();
        counts.forEach((entity, count) -> {
            if (entity != null && count != null && count > 0) sanitized.put(entity, count);
        });
        return Map.copyOf(sanitized);
    }

    record WarningScope(UUID recipient, ResourceLocation level) {
        boolean matches(UUID currentRecipient, ResourceLocation currentLevel) {
            return recipient.equals(currentRecipient) && level.equals(currentLevel);
        }
    }

    static WarningScope warningScope(UUID recipient, ResourceLocation level) {
        return recipient == null || level == null ? null : new WarningScope(recipient, level);
    }

    record PacketState(long telegraphUntil, BlockPos position, int sector, boolean continuation,
                       int queued, boolean heavySpawned,
                       Map<ResourceLocation, Integer> packetCounts) {}
}
