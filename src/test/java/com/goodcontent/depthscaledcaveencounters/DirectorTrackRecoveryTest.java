package com.goodcontent.depthscaledcaveencounters;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class DirectorTrackRecoveryTest {
    private final UUID player = UUID.randomUUID();

    @Test void nonfiniteSavedTrackCannotPoisonFuturePressure() {
        for (double invalid : new double[]{Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
            var entry = new CompoundTag();
            entry.putDouble("Pressure", invalid);
            entry.putDouble("Jitter", invalid);
            entry.putDouble("InjuryRelief", invalid);
            var restored = load(entry);
            assertEquals(0.0, restored.pressure());
            assertEquals(0.5, restored.jitter());
            assertEquals(0.0, restored.injuryRelief());
            assertTrue(DirectorPolicy.advancePressure(restored.pressure(), 1.0, 60.0, true, false,
                    false, restored.injuryRelief(), false, false, 480) > 0.0);
        }
    }

    @Test void malformedWaterwayProgressCannotSkipInitialWarningButReadyRetrySurvives() {
        var entry = new CompoundTag();
        entry.putInt("AquaticProgress", 601);
        assertEquals(0, load(entry).aquaticProgress());
        entry.putInt("AquaticCadence", 600);
        assertEquals(0, load(entry).aquaticProgress());
        entry.putInt("AquaticProgress", 600);
        entry.putLong("AquaticRetryAt", 500);
        var ready = load(entry);
        assertEquals(600, ready.aquaticProgress());
        assertEquals(600, ready.aquaticCadence());
        assertEquals(500, ready.aquaticRetryAt());
    }

    @Test void debugCopyPreservesPreviouslySecuredTerrain() {
        var entry = new CompoundTag();
        entry.putInt("ProbeFailures", 3);
        var original = load(entry);
        var debug = original.debugCopy();
        assertEquals(3, debug.probeFailures());
        debug.probeFailures(0);
        assertEquals(3, original.probeFailures());
    }

    private DirectorSavedData.Track load(CompoundTag entry) {
        entry.putUUID("Player", player);
        var tracks = new ListTag();
        tracks.add(entry);
        var root = new CompoundTag();
        root.put("Tracks", tracks);
        return DirectorSavedData.load(root).peekTrack(player);
    }
}
