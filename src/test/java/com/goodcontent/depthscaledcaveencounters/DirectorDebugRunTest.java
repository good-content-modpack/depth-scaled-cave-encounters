package com.goodcontent.depthscaledcaveencounters;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class DirectorDebugRunTest {
    @Test void compressedBuildUpRetainsHealthRouteRecoveryAndDepthGates() {
        for (double depth : new double[]{.01, .5, 1}) {
            DirectorDebugRun run = new DirectorDebugRun(null, true);
            double pressure = 0;
            for (int i = 0; i < 21; ++i) {
                if (i < 20) assertTrue(pressure < 1);
                double next = DirectorPolicy.advancePressure(pressure, depth, 330, true, false, false, 0, false, false, 480);
                pressure = run.pressure(pressure, next, 330, depth);
            }
            assertEquals(1, pressure);
            for (boolean fast : new boolean[]{true, false}) {
                DirectorDebugRun blocked = new DirectorDebugRun(null, fast);
                blocked.advancePressure();
                for (int gate = 0; gate < 3; ++gate) {
                    double held = DirectorPolicy.advancePressure(.25, depth, 330, true, gate == 0, gate == 1, 0, gate == 2, false, 480);
                    assertEquals(.25, blocked.pressure(.25, held, 330, depth));
                }
                assertEquals(1, blocked.pressure(.25, .26, 330, depth));
            }
        }
    }

    @Test void oneRunCannotWriteThroughToSavedPressureCooldownOrOtherPlayers() {
        DirectorSavedData data = new DirectorSavedData();
        UUID player = UUID.randomUUID();
        var track = data.track(player);
        track.pressure(.45);
        track.completedSurge();
        data.track(UUID.randomUUID()).pressure(.8);
        CompoundTag before = data.save(new CompoundTag());
        DirectorDebugRun run = new DirectorDebugRun(track, true);
        assertTrue(run.track.bossReady(1));
        run.track.bossSpawned(1);
        run.track.pressure(1);
        run.track.recoveryUntil(400);
        assertFalse(run.track.bossReady(2));
        assertTrue(track.bossReady(2));
        assertEquals(before, data.save(new CompoundTag()));
        assertEquals(.45, DirectorSavedData.load(before).peekTrack(player).pressure());
        assertFalse(new DirectorDebugRun(null, true).track.bossReady(1));
    }

    @Test void timerBudgetIncludesWarningAndPausePreservesRemainingTicks() {
        DirectorDebugRun run = new DirectorDebugRun(null, true);
        var profile = new DirectorPolicy.Profile(400, 2400, 1800, 20, 10, 80, true);
        assertEquals(2400, 400 + profile.warningTicks() + run.surgeTicks(profile));
        assertEquals(2400, new DirectorDebugRun(null, false).surgeTicks(profile));
        run.pause(100);
        assertEquals(100, run.now(400));
        assertEquals(300, run.resume(400));
        assertFalse(run.paused());
        assertEquals(401, run.now(401));
    }

    @Test void debugLineagesAreNeverRestoredIntoTheNextSession() {
        var data = new DirectorLineages();
        for (boolean debug : new boolean[]{true, false}) {
            var family = data.beginFamily(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                    GeologicalDefinition.Offspring.NONE, false);
            family.debug = debug;
            family.pending = false;
        }
        var saved = data.save(new CompoundTag());
        assertEquals(1, saved.getList("Lineages", Tag.TAG_COMPOUND).size());
        assertEquals(saved, DirectorLineages.load(saved).save(new CompoundTag()));
    }
}
