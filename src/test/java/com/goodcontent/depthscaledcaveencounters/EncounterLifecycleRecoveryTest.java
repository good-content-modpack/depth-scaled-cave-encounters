package com.goodcontent.depthscaledcaveencounters;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.goodcontent.depthscaledcaveencounters.DirectorPolicy.Phase.*;
import static org.junit.jupiter.api.Assertions.*;

class EncounterLifecycleRecoveryTest {
    @Test void refusesTerminalOrRecursivelySuspendedSavedOwnership() {
        assertFalse(EncounterPersistencePolicy.restoresLivePhase(RETIRED, WARNING));
        assertFalse(EncounterPersistencePolicy.restoresLivePhase(SUSPENDED, SUSPENDED));
        assertFalse(EncounterPersistencePolicy.restoresLivePhase(SUSPENDED, RETIRED));
        assertFalse(EncounterPersistencePolicy.restoresLivePhase(SUSPENDED, EncounterPersistencePolicy.parsePhase("bad")));
        assertTrue(EncounterPersistencePolicy.restoresLivePhase(SUSPENDED, RECOVERY));
        assertTrue(EncounterPersistencePolicy.restoresLivePhase(SURGE, null));
    }

    @Test void missingFixedDefinitionCannotResumeAsUnmapped() {
        var saved = new CompoundTag();
        assertFalse(EncounterEcology.missingSavedFixedDefinition(saved, Map.of()));
        saved.putString("BlendPrimary", "removed_provider:abyss");
        assertTrue(EncounterEcology.missingSavedFixedDefinition(saved, Map.of()));
        saved.put("GeologicalVotes", new CompoundTag());
        assertFalse(EncounterEcology.missingSavedFixedDefinition(saved, Map.of()));
    }

    @Test void mergeCarriesOneCoherentLaterLifecycleAndItsOwnTimer() {
        var recovering = new EncounterPersistencePolicy.Lifecycle(RECOVERY, 160L, WARNING, 0L, "none");
        var stalledSurge = new EncounterPersistencePolicy.Lifecycle(SUSPENDED, 99L, SURGE, 2_000L, "route_unavailable");
        var offlineRecovery = new EncounterPersistencePolicy.Lifecycle(SUSPENDED, 88L, RECOVERY, 80L, "participants_offline");
        assertEquals(recovering, EncounterPersistencePolicy.mergeLifecycle(List.of(stalledSurge, recovering), 100L));
        assertEquals(offlineRecovery, EncounterPersistencePolicy.mergeLifecycle(List.of(recovering, offlineRecovery, stalledSurge), 100L));
        assertEquals(180L, EncounterPersistencePolicy.deadlineAfter(100L, offlineRecovery.remaining()));
    }

    @Test void oldWarningsCannotAuthorizeOtherRecipientsOrDimensions() {
        var warned = new UUID(0, 1);
        var other = new UUID(0, 2);
        var overworld = new ResourceLocation("minecraft:overworld");
        var nether = new ResourceLocation("minecraft:the_nether");
        assertNull(EncounterPersistencePolicy.warningScope(null, overworld));
        assertNull(EncounterPersistencePolicy.warningScope(warned, null));
        var scope = EncounterPersistencePolicy.warningScope(warned, overworld);
        assertTrue(scope.matches(warned, overworld));
        assertFalse(scope.matches(other, overworld));
        assertFalse(scope.matches(warned, nether));
    }

    @Test void packetDistanceIsCenteredAndRecheckedAgainstMovingTargetAndOtherObservers() {
        var floor = new BlockPos(-1, -24, 0);
        var inner = new Vec3(7.5, -24, .5);
        var outer = new Vec3(15.5, 200, .5);
        assertTrue(DirectorPolicy.packetRange(floor, inner, List.of(inner), 8, 16));
        assertTrue(DirectorPolicy.packetRange(floor, outer, List.of(outer), 8, 16));
        var movedTooClose = new Vec3(7.49, -24, .5);
        assertFalse(DirectorPolicy.packetRange(floor, movedTooClose, List.of(), 8, 16));
        assertFalse(DirectorPolicy.packetRange(floor, outer, List.of(movedTooClose), 8, 16));
        assertFalse(DirectorPolicy.packetRange(floor, new Vec3(15.51, -24, .5), List.of(), 8, 16));
    }

    @Test void failedRouteWaitsUpToOneSecondUnlessPursuitChanges() {
        long earliest = EncounterPersistencePolicy.nextApproachProbe(100L);
        for (long tick = 101L; tick < 120L; tick++) {
            assertFalse(EncounterPersistencePolicy.shouldProbeApproach(tick, earliest, false));
        }
        assertTrue(EncounterPersistencePolicy.shouldProbeApproach(120L, earliest, false));
        assertTrue(EncounterPersistencePolicy.shouldProbeApproach(101L, earliest, true));
        assertEquals(Long.MAX_VALUE, EncounterPersistencePolicy.nextApproachProbe(Long.MAX_VALUE - 1L));
    }
}
