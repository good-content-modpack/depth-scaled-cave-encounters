package com.goodcontent.depthscaledcaveencounters;

import java.util.UUID;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.AABB;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SpawnAdmissionBoundariesTest {
    @Test void proposedBoxMustFitAllFourBorderEdges() {
        assertTrue(RootReplacementBody.containsBody(new AABB(0, 0, 0, 10, 2, 10), 0, 10, 0, 10));
        for (var bounds : new AABB[]{new AABB(-0.01, 0, 2, 3, 2, 3), new AABB(2, 0, 2, 10.01, 2, 3),
                new AABB(2, 0, -0.01, 3, 2, 3), new AABB(2, 0, 2, 3, 2, 10.01)}) {
            assertFalse(RootReplacementBody.containsBody(bounds, 0, 10, 0, 10));
        }
    }

    @Test void nativeCandidateIsStillSubjectToCallerSelectionPolicy() {
        var id = new ResourceLocation("test:native_monster");
        assertFalse(DirectorPolicy.nativeEntryAllowed(id, 4, ignored -> false));
        assertTrue(DirectorPolicy.nativeEntryAllowed(id, 4, entry -> entry.entity().equals(id)
                && entry.role() == EcologyDefinition.Role.LINE && entry.cost() == 4));
    }

    @Test void boatsOnDryDeckDoNotLookThroughItForWater() {
        assertFalse(WaterwayDirector.boatExposed(false, () -> fail("A dry boat must not query depth")));
        assertFalse(WaterwayDirector.boatExposed(true, () -> false));
        assertTrue(WaterwayDirector.boatExposed(true, () -> true));
    }

    @Test void fixtureTrackRemovalDoesNotTouchOtherPersistedPlayers() {
        var owned = UUID.randomUUID();
        var other = UUID.randomUUID();
        var data = new DirectorSavedData();
        data.track(owned).pressure(.45);
        var before = data.track(other);
        data.removeFixtureTrack(owned);
        assertNull(data.peekTrack(owned));
        assertSame(before, data.peekTrack(other));
    }
}
