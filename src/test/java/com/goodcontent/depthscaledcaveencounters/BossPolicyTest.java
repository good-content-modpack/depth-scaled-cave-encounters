package com.goodcontent.depthscaledcaveencounters;

import net.minecraft.nbt.CompoundTag;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class BossPolicyTest {
    @Test void rareEscalationIsPerEncounterNotAnOrdinaryRosterWeight() {
        assertEquals(0, BossPolicy.chance(.499));
        assertEquals(.005, BossPolicy.chance(.5), 1e-9);
        assertEquals(.035, BossPolicy.chance(.75), 1e-9);
        assertEquals(.20, BossPolicy.chance(1), 1e-9);
        for (int i = 1; i <= 100; i++) assertTrue(BossPolicy.chance(i / 100d) >= BossPolicy.chance((i - 1) / 100d));
        var boss = new EcologyDefinition.Entry(BossPolicy.LIFESTEALER, EcologyDefinition.Role.BOSS, .5, 1, 14, 1, 1);
        var heavy = new EcologyDefinition.Entry(BossPolicy.bic("skeleton_thrasher"), EcologyDefinition.Role.HEAVY, .68, 1);
        assertFalse(BossPolicy.accepts(null, boss));
        assertTrue(BossPolicy.accepts(null, heavy));
        assertFalse(BossPolicy.accepts(null, new EcologyDefinition.Entry(BossPolicy.LIFESTEALER,
                EcologyDefinition.Role.HEAVY, .5, 1)));
        assertFalse(BossPolicy.accepts(null, new EcologyDefinition.Entry(BossPolicy.TRUE_FORM,
                EcologyDefinition.Role.HEAVY, .5, 1)));
        assertTrue(BossPolicy.accepts(BossPolicy.LIFESTEALER, boss));
        assertFalse(BossPolicy.accepts(BossPolicy.LIFESTEALER, heavy));
        assertFalse(BossPolicy.accepts(BossPolicy.bic("missioner"), boss));
        assertTrue(boss.role().exclusive());
        assertTrue(BossPolicy.isBoss(BossPolicy.TRUE_FORM));
        var profile = BossPolicy.profile(DirectorPolicy.scaleProfile(DirectorPolicy.nativeSpec(), 1, .4), 23);
        assertEquals(460, profile.warningTicks());
        assertEquals(6000, profile.recoveryTicks());
        assertEquals(1, profile.activeTargetPerPlayer());
    }

    @Test void priorSurgeAndSharedCooldownSurviveReloadAndDeathCannotEraseCooldown() {
        UUID player = UUID.randomUUID();
        DirectorSavedData data = new DirectorSavedData();
        var track = data.track(player);
        assertFalse(track.bossReady(100));
        track.completedSurge();
        assertTrue(track.bossReady(100));
        track.bossSpawned(100);
        assertFalse(track.bossReady(36100));
        track.completedSurge();
        data = DirectorSavedData.load(data.save(new CompoundTag()));
        assertFalse(data.track(player).bossReady(36099));
        assertTrue(data.track(player).bossReady(36100));
        data.reset(player);
        data.track(player).completedSurge();
        assertFalse(data.track(player).bossReady(36099));
    }
}
