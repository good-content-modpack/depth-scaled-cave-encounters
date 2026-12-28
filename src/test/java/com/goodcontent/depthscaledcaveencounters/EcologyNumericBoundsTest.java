package com.goodcontent.depthscaledcaveencounters;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class EcologyNumericBoundsTest {
    private static final ResourceLocation ID = new ResourceLocation("fixture", "limits");

    @Test void fixedAndGeologicalRostersAllowExactLimitButRejectOverflowIncludingDefaultWeights() {
        var input = fixedProfile();
        input.getAsJsonArray("roster").get(0).getAsJsonObject().addProperty("weight", Integer.MAX_VALUE - 6);
        var fixed = EcologyDefinition.parse(ID, input);
        assertNotNull(fixed.pick(RandomSource.create(1), 1.0));
        assertEquals(2, new GeologicalDefinition(ID, null, 0, List.of(), geological(fixed.roster()), null).director().size());

        input.getAsJsonArray("roster").get(0).getAsJsonObject().addProperty("weight", Integer.MAX_VALUE - 5);
        assertThrows(IllegalArgumentException.class, () -> EcologyDefinition.parse(ID, input));
        var tooHeavy = new EcologyDefinition.Entry(new ResourceLocation("fixture", "first"),
                EcologyDefinition.Role.LINE, 0, Integer.MAX_VALUE - 5);
        assertThrows(IllegalArgumentException.class, () -> new GeologicalDefinition(ID, null, 0, List.of(),
                geological(List.of(tooHeavy, fixed.roster().get(1))), null));
    }

    @Test void fixedEcologyRejectsMalformedBoundsBeforeTheyCanSkipTheNativeWarning() {
        var negative = fixedProfile();
        negative.getAsJsonObject("warning_seconds").addProperty("minimum", -1);
        assertThrows(IllegalArgumentException.class, () -> EcologyDefinition.parse(ID, negative));
        var reversed = fixedProfile();
        reversed.getAsJsonObject("warning_seconds").addProperty("minimum", 21);
        assertThrows(IllegalArgumentException.class, () -> EcologyDefinition.parse(ID, reversed));
        var overflowing = fixedProfile();
        overflowing.addProperty("surge_seconds", 107_374_183);
        assertThrows(IllegalArgumentException.class, () -> EcologyDefinition.parse(ID, overflowing));
        var fractional = fixedProfile();
        fractional.getAsJsonArray("roster").get(0).getAsJsonObject().addProperty("maximum_per_encounter", 0.5);
        assertThrows(IllegalArgumentException.class, () -> EcologyDefinition.parse(ID, fractional));
        var nan = fixedProfile();
        nan.getAsJsonArray("roster").get(0).getAsJsonObject().addProperty("minimum_depth", "NaN");
        assertThrows(IllegalArgumentException.class, () -> EcologyDefinition.parse(ID, nan));
    }

    @Test void fractionalGeologicalSchemaAndWrappedWaterwayCountsAreNotNormalizedIntoValidData() {
        var geology = new JsonObject();
        geology.addProperty("schema_version", 2.5);
        assertTrue(assertThrows(IllegalArgumentException.class, () -> GeologicalDefinition.parse(ID, geology))
                .getMessage().contains("exact integer schema_version"));
        var waterways = JsonParser.parseString("""
                {"minimum_seconds":60,"maximum_seconds":600,
                 "roster":[{"entity":"minecraft:drowned","weight":1,"count":4294967297}]}
                """).getAsJsonObject();
        assertTrue(assertThrows(IllegalArgumentException.class, () -> WaterwayRegistry.parse(waterways))
                .getMessage().contains("exact integer count"));
    }

    @Test void lowercaseLineParsesWithTurkishDefaultLocale() {
        var original = java.util.Locale.getDefault();
        try {
            java.util.Locale.setDefault(java.util.Locale.forLanguageTag("tr-TR"));
            assertEquals(EcologyDefinition.Role.LINE, EcologyDefinition.parse(ID, fixedProfile()).roster().get(0).role());
        } finally {
            java.util.Locale.setDefault(original);
        }
    }

    private static List<GeologicalDefinition.Entry> geological(List<EcologyDefinition.Entry> entries) {
        return entries.stream().map(entry -> new GeologicalDefinition.Entry(entry, GeologicalDefinition.Condition.NONE,
                "", GeologicalDefinition.Offspring.NONE)).toList();
    }

    private static JsonObject fixedProfile() {
        return JsonParser.parseString("""
                {"cadence_seconds":{"minimum":60,"maximum":120},"warning_seconds":{"minimum":10,"maximum":20},
                 "surge_seconds":60,"recovery_seconds":60,"deep_budget_per_player":20,
                 "deep_active_target_per_player":5,"packet_interval_ticks":20,
                 "roster":[{"entity":"fixture:first","role":"line"},{"entity":"fixture:second","role":"common"}]}
                """).getAsJsonObject();
    }
}
