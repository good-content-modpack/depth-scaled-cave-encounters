package com.goodcontent.depthscaledcaveencounters;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class EncounterEcologyTest {
    private static JsonObject timing() {
        return JsonParser.parseString("""
                {"cadence_seconds":{"minimum":180,"maximum":300},"warning_seconds":{"minimum":10,"maximum":24},
                 "surge_seconds":90,"recovery_seconds":75,"deep_budget_per_player":72,
                 "deep_active_target_per_player":36,"packet_interval_ticks":100,"maximize_directions":false,
                 "warning_sounds":["fixture:bone"]}
                """).getAsJsonObject();
    }

    private static GeologicalDefinition habitat(String name, int cadence, boolean directions) {
        ResourceLocation id = new ResourceLocation("fixture", name);
        JsonObject profile = timing();
        profile.getAsJsonObject("cadence_seconds").addProperty("minimum", cadence);
        profile.addProperty("maximize_directions", directions);
        profile.addProperty("deep_budget_per_player", cadence / 3);
        profile.getAsJsonArray("warning_sounds").set(0, new com.google.gson.JsonPrimitive(id.toString()));
        var entry = new GeologicalDefinition.Entry(new EcologyDefinition.Entry(id, EcologyDefinition.Role.COMMON, 0, 1),
                GeologicalDefinition.Condition.NONE, "", GeologicalDefinition.Offspring.NONE);
        return new GeologicalDefinition(id, null, 0, List.of(), List.of(entry), GeologicalDefinition.encounter(id, profile));
    }

    @Test void allRepresentedHabitatsContributeToFrozenTimingAndAudio() {
        var a = habitat("a", 180, false);
        var b = habitat("b", 240, true);
        var c = habitat("c", 300, true);
        var mix = EncounterEcology.geological(new GeologicalRegistry.Sample(Map.of(a, 7, b, 2, c, 1), 10, "none"));
        assertEquals(204, mix.average(EcologyDefinition::cadenceMinimumSeconds));
        assertEquals(new DirectorPolicy.ProfileSpec(10, 24, 90, 75, 68, 36, 100, false), mix.spec());
        RandomSource random = RandomSource.create(7501);
        Set<ResourceLocation> heard = new HashSet<>();
        for (int i = 0; i < 100; i++) heard.addAll(mix.warningSounds(random));
        assertEquals(Set.of(a.id(), b.id(), c.id()), heard);
        CompoundTag saved = new CompoundTag();
        mix.save(saved);
        assertFalse(saved.contains("BlendPrimary"));
        assertEquals(mix, EncounterEcology.restore(saved, Map.of(a.id(), a, b.id(), b, c.id(), c), Map.of()));
        assertFalse(mix.fallback().primary().roster().stream().anyMatch(e -> heard.contains(e.entity())));
    }

    @Test void syntheticGeneralAndSameNamedAuthoredHabitatRoundTripIndependently() {
        var authoredId = new ResourceLocation("depth_scaled_cave_encounters:unmapped");
        var generalId = new ResourceLocation("fixture:legacy");
        var legacy = new GeologicalDefinition(generalId, null, 0, List.of(), habitat("legacy", 180, false).director(), null);
        var authoredTiming = timing();
        authoredTiming.getAsJsonObject("cadence_seconds").addProperty("minimum", 240);
        var authored = new GeologicalDefinition(authoredId, null, 0, List.of(), legacy.director(),
                GeologicalDefinition.encounter(authoredId, authoredTiming));
        var original = EncounterEcology.geological(new GeologicalRegistry.Sample(Map.of(legacy, 6, authored, 4), 10, "none"));
        var saved = new CompoundTag();
        original.save(saved);
        assertEquals(6, saved.getInt("GeologicalGeneralVotes"));
        assertEquals(4, saved.getCompound("GeologicalVotes").getInt(authoredId.toString()));
        assertEquals(original, EncounterEcology.restore(saved, Map.of(authoredId, authored), Map.of()));
    }

    @Test void rejectsImpossibleTotalsBeforeMergingMissingHabitatsAndStaysUnmappedOnResave() {
        var habitat = habitat("current", 240, false);
        var saved = new CompoundTag();
        var votes = new CompoundTag();
        votes.putInt("fixture:removed_a", 80);
        votes.putInt("fixture:removed_b", 80);
        votes.putInt(habitat.id().toString(), 10);
        saved.put("GeologicalVotes", votes);
        var lookup = Map.of(habitat.id(), habitat);
        var restored = EncounterEcology.restore(saved, lookup, Map.of());
        assertEquals("unmapped", restored.source());
        var resaved = new CompoundTag();
        restored.save(resaved);
        assertEquals(restored, EncounterEcology.restore(resaved, lookup, Map.of()));
        votes.putInt("fixture:removed_b", 35);
        assertEquals("geology", EncounterEcology.restore(saved, lookup, Map.of()).source());
        saved.putInt("GeologicalGeneralVotes", 1);
        assertEquals("unmapped", EncounterEcology.restore(saved, lookup, Map.of()).source());
    }

    @Test void removingOptionalHabitatDoesNotBlockAValidReplacementButUnreadableInputDoes() {
        var first = new ResourceLocation("fixture:first");
        var removed = new ResourceLocation("fixture:removed");
        var schemaOne = new JsonObject();
        var schemaTwo = new JsonObject();
        schemaTwo.add("encounter", timing());
        // Supply the pure decoded definition shape without binding any native block tags.
        java.util.function.BiFunction<ResourceLocation, JsonObject, GeologicalDefinition> decode = (id, data) ->
                new GeologicalDefinition(id, null, 0, List.of(), habitat(id.getPath(), 180, false).director(),
                        data.has("encounter") ? GeologicalDefinition.encounter(id, data.getAsJsonObject("encounter")) : null);
        var before = GeologicalRegistry.parseDefinitions(Map.of(first, schemaTwo, removed, schemaOne), decode);
        var next = GeologicalRegistry.parseDefinitions(Map.of(first, schemaOne), decode);
        assertNotNull(before.get(first).encounter());
        assertTrue(before.containsKey(removed));
        assertEquals(Set.of(first), next.keySet());
        assertNull(next.get(first).encounter());
        var rejected = assertThrows(IllegalArgumentException.class, () -> GeologicalRegistry.parseDefinitions(
                Map.of(first, schemaOne, removed, com.google.gson.JsonNull.INSTANCE), decode));
        assertTrue(rejected.getMessage().contains(removed.toString()));
        assertEquals(2, before.size());
    }

    @Test void sparseSamplesNeverImportLegacyNoiseOrBiomeMonsters() {
        var rare = habitat("rare", 180, true);
        var mix = EncounterEcology.geological(new GeologicalRegistry.Sample(Map.of(rare, 7), 7, "insufficient_mapped_rock"));
        assertEquals("depth_scaled_cave_encounters:unmapped", mix.label());
        assertEquals(DirectorPolicy.nativeSpec(), mix.spec());
        assertTrue(mix.fallback().primary().roster().stream().allMatch(entry ->
                entry.role() == EcologyDefinition.Role.COMMON && entry.maximumPerEncounter() > 0));
        CompoundTag saved = new CompoundTag();
        mix.save(saved);
        assertEquals(mix, EncounterEcology.restore(saved, Map.of(), Map.of(rare.id(), rare.encounter())));
        assertNull(EncounterEcology.restore(new CompoundTag(), Map.of(), Map.of()));
    }

    @Test void historicalBlendsAndFixedProfilesSurviveWithoutRecomputingTerritory() {
        var a = habitat("undead", 180, false).encounter();
        var b = habitat("spirits", 240, true).encounter();
        CompoundTag saved = new CompoundTag();
        saved.putString("BlendPrimary", a.id().toString());
        saved.putString("BlendSecondary", b.id().toString());
        saved.putDouble("BlendWeight", 0.25);
        var legacy = Map.of(a.id(), a, b.id(), b);
        var restored = EncounterEcology.restore(saved, Map.of(), legacy);
        assertEquals(new EcologyRegistry.Blend(a, b, 0.25), restored.fallback());
        var fixed = EncounterEcology.fixed(a);
        CompoundTag fixedSave = new CompoundTag();
        fixed.save(fixedSave);
        assertEquals(fixed, EncounterEcology.restore(fixedSave, Map.of(), legacy));
    }

    @Test void invalidOrIncompleteBehaviorIsRejected() {
        ResourceLocation id = new ResourceLocation("fixture:rock");
        for (String key : timing().keySet()) {
            JsonObject data = timing();
            data.remove(key);
            assertThrows(IllegalArgumentException.class, () -> GeologicalDefinition.encounter(id, data), key);
        }
        JsonObject flipped = timing();
        flipped.getAsJsonObject("warning_seconds").addProperty("minimum", 25);
        assertThrows(IllegalArgumentException.class, () -> GeologicalDefinition.encounter(id, flipped));
        JsonObject noise = timing();
        noise.addProperty("noise_scale", 768);
        assertThrows(IllegalArgumentException.class, () -> GeologicalDefinition.encounter(id, noise));
        JsonObject interval = timing();
        interval.addProperty("packet_interval_ticks", 0);
        assertThrows(IllegalArgumentException.class, () -> GeologicalDefinition.encounter(id, interval));
    }
}
