package com.goodcontent.depthscaledcaveencounters;

import com.google.gson.JsonParser;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class OptionalSpawnAuthorityTest {
    @Test void optionalMissingIdNeverDereferencesADefaultedRegistry() {
        var optional = new ResourceLocation("born_in_chaos_v1:krampus");
        var reads = new AtomicInteger();
        assertNull(ExactEntityTypes.present(optional, id -> false, id -> {
            reads.incrementAndGet();
            return "vanilla fallback";
        }));
        assertEquals(0, reads.get());
        assertEquals("actual provider", ExactEntityTypes.present(optional, optional::equals, id -> "actual provider"));
    }

    @Test void authoredWaterwayRosterExcludesAllMissingProviderWeights() throws Exception {
        var path = "/data/depth_scaled_cave_encounters/waterway_encounters/overworld.json";
        try (var stream = getClass().getResourceAsStream(path)) {
            assertNotNull(stream);
            var json = JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8)).getAsJsonObject();
            var definition = WaterwayRegistry.parse(json);
            var drowned = new ResourceLocation("minecraft:drowned");
            var installed = Map.of(drowned, "real drowned");
            var available = WaterwayDirector.available(definition,
                id -> ExactEntityTypes.present(id, installed::containsKey, ignored -> "real drowned"));
            assertTrue(definition.roster().size() > 1);
            assertEquals(1, available.size());
            assertEquals(drowned, available.get(0).entry().entity());
            assertEquals(3, available.get(0).entry().weight());
            assertEquals("real drowned", available.get(0).type());
        }
    }

    @Test void disabledDirectorLetsOrdinaryBossesSpawnButKeepsIndependentPunishments() {
        var directorBoss = BossPolicy.LIFESTEALER;
        assertTrue(BossPolicy.isBoss(directorBoss));
        assertTrue(BornEncounters.exclusive(directorBoss, true));
        assertFalse(BornEncounters.exclusive(directorBoss, false));
        assertTrue(BornEncounters.exclusive(BossPolicy.bic("krampus"), false));
        assertFalse(BornEncounters.exclusive(new ResourceLocation("minecraft:zombie"), true));
    }

    @Test void failedSurfacePunishmentCanCreateDebtWithoutOverflowOrOtherPlayerMutation() {
        var species = BossPolicy.bic("krampus");
        var first = new net.minecraft.nbt.CompoundTag();
        var second = new net.minecraft.nbt.CompoundTag();
        String persisted = net.minecraft.world.entity.player.Player.PERSISTED_NBT_TAG;
        BornEncounters.owePunishment(first, species);
        var firstDebt = first.getCompound(persisted).getCompound(BornEncounters.PENDING);
        assertEquals(1, firstDebt.getInt(species.toString()));
        assertTrue(second.isEmpty());
        firstDebt.putInt(species.toString(), Integer.MAX_VALUE);
        BornEncounters.owePunishment(first, species);
        assertEquals(Integer.MAX_VALUE, firstDebt.getInt(species.toString()));
    }

    @Test void waterwayPacketWithSevenNearbyConsumesOnlyOneAcceptedJoin() {
        var calls = new AtomicInteger();
        assertEquals(1, WaterwayDirector.fillPacket(4, () -> 7, () -> calls.incrementAndGet() > 1));
        assertEquals(2, calls.get()); // a vetted failure is not counted as an insertion
        assertEquals(0, WaterwayDirector.fillPacket(4, () -> 8, () -> { throw new AssertionError("local cap"); }));
    }

    @Test void deathBookkeepingRunsAfterOrdinaryVetoesAndDoesNotReceiveCanceledEvents() throws Exception {
        var handler = DepthDirectorEvents.class.getDeclaredMethod("livingDied", LivingDeathEvent.class);
        var subscriber = handler.getAnnotation(SubscribeEvent.class);
        assertNotNull(subscriber);
        assertEquals(EventPriority.LOWEST, subscriber.priority());
        assertFalse(subscriber.receiveCanceled());
    }
}
