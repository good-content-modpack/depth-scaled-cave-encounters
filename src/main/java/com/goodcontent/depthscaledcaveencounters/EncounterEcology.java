package com.goodcontent.depthscaledcaveencounters;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.ToIntFunction;
import java.util.stream.Collectors;

/** Frozen timing and warning identity. SpawnLocator still samples the actual spawn block independently. */
record EncounterEcology(Map<EcologyDefinition, Integer> votes, EcologyRegistry.Blend fallback) {
    private static final int SAMPLE_WIDTH = GeologyWeights.OFFSETS.length;
    private static final int MAX_VOTES = SAMPLE_WIDTH * SAMPLE_WIDTH * SAMPLE_WIDTH;

    // A bounded, shallow-safe roster for unrecognized rock. Never use a timing profile as a spawn roster:
    // doing so would bypass the geological entry's position, gamerule and offspring checks.
    private static final ResourceLocation GENERAL_ID = new ResourceLocation("depth_scaled_cave_encounters:unmapped");
    private static final EcologyDefinition GENERAL = new EcologyDefinition(
            GENERAL_ID, 0,
            DirectorPolicy.NATIVE_CADENCE_MIN, DirectorPolicy.NATIVE_CADENCE_MAX,
            DirectorPolicy.NATIVE_WARNING_MIN, DirectorPolicy.NATIVE_WARNING_MAX,
            DirectorPolicy.NATIVE_SURGE_SECONDS, DirectorPolicy.NATIVE_RECOVERY_SECONDS,
            DirectorPolicy.NATIVE_DEEP_BUDGET, DirectorPolicy.NATIVE_DEEP_ACTIVE, DirectorPolicy.NATIVE_PACKET_INTERVAL,
            false, List.of(new ResourceLocation("minecraft:entity.spider.ambient")), List.of(
                    new EcologyDefinition.Entry(new ResourceLocation("minecraft:spider"), EcologyDefinition.Role.COMMON, 0, 0, 1, 4, 12),
                    new EcologyDefinition.Entry(new ResourceLocation("born_in_chaos_v1:decrepit_skeleton"), EcologyDefinition.Role.COMMON, 0, 0, 1, 4, 12)));
    private static final EcologyRegistry.Blend UNMAPPED = new EcologyRegistry.Blend(GENERAL, null, 0);

    EncounterEcology {
        votes = Collections.unmodifiableMap(new LinkedHashMap<>(votes));
        if (votes.values().stream().anyMatch(count -> count <= 0))
            throw new IllegalArgumentException("Nonpositive geological vote");
    }

    static EncounterEcology fixed(EcologyDefinition definition) {
        return new EncounterEcology(Map.of(), new EcologyRegistry.Blend(definition, null, 0));
    }

    static EncounterEcology geological(GeologicalRegistry.Sample sample) {
        Map<EcologyDefinition, Integer> profiles = new LinkedHashMap<>();
        if (sample.mapped()) sample.votes().forEach((habitat, count) ->
                profiles.merge(habitat.encounter() == null ? GENERAL : habitat.encounter(), count, Integer::sum));
        return new EncounterEcology(profiles, UNMAPPED);
    }

    int average(ToIntFunction<EcologyDefinition> field) {
        if (votes.isEmpty()) {
            int primary = field.applyAsInt(fallback.primary());
            return fallback.secondary() == null ? primary
                    : (int) Math.round(fallback.mix(primary, field.applyAsInt(fallback.secondary())));
        }
        long sum = 0, count = 0;
        for (var entry : votes.entrySet()) {
            sum += (long) field.applyAsInt(entry.getKey()) * entry.getValue();
            count += entry.getValue();
        }
        return (int) Math.round((double) sum / count);
    }

    DirectorPolicy.ProfileSpec spec() {
        return new DirectorPolicy.ProfileSpec(average(EcologyDefinition::warningMinimumSeconds),
                average(EcologyDefinition::warningMaximumSeconds), average(EcologyDefinition::surgeSeconds),
                average(EcologyDefinition::recoverySeconds), average(EcologyDefinition::deepBudgetPerPlayer),
                average(EcologyDefinition::deepActiveTargetPerPlayer), average(EcologyDefinition::packetIntervalTicks),
                average(profile -> profile.maximizeDirections() ? 1 : 0) == 1);
    }

    List<ResourceLocation> warningSounds(RandomSource random) {
        if (votes.isEmpty()) return fallback.choose(random).warningSounds();
        int roll = random.nextInt(votes.values().stream().mapToInt(Integer::intValue).sum());
        for (var entry : votes.entrySet()) {
            roll -= entry.getValue();
            if (roll < 0) return entry.getKey().warningSounds();
        }
        throw new IllegalStateException("Invalid habitat votes");
    }

    String label() {
        return votes.isEmpty() ? fallback.label() : votes.entrySet().stream()
                .map(e -> e.getKey().id().toString() + (votes.size() == 1 ? "" : "@" + e.getValue()))
                .collect(Collectors.joining("+"));
    }

    String source() {
        if (!votes.isEmpty()) return "geology";
        return fallback == UNMAPPED ? "unmapped" : "fixed_or_legacy";
    }

    void save(CompoundTag tag) {
        if (fallback == UNMAPPED) {
            CompoundTag habitats = new CompoundTag();
            votes.forEach((profile, count) -> {
                if (profile != GENERAL) habitats.putInt(profile.id().toString(), count);
            });
            tag.putInt("GeologicalGeneralVotes", votes.getOrDefault(GENERAL, 0));
            tag.put("GeologicalVotes", habitats); // Empty means explicitly unmapped, not biome-native.
        } else {
            tag.putString("BlendPrimary", fallback.primary().id().toString());
            if (fallback.secondary() != null) tag.putString("BlendSecondary", fallback.secondary().id().toString());
            tag.putDouble("BlendWeight", fallback.secondaryWeight());
        }
    }

    static boolean missingSavedFixedDefinition(CompoundTag tag, Map<ResourceLocation, EcologyDefinition> legacy) {
        if (tag.contains("GeologicalVotes") || !tag.contains("BlendPrimary")) return false;
        ResourceLocation first = ResourceLocation.tryParse(tag.getString("BlendPrimary"));
        return first == null || !legacy.containsKey(first);
    }

    static EncounterEcology restore(CompoundTag tag, Map<ResourceLocation, GeologicalDefinition> geology,
                                    Map<ResourceLocation, EcologyDefinition> legacy) {
        if (tag.contains("GeologicalVotes")) {
            CompoundTag habitats = tag.getCompound("GeologicalVotes");
            Map<EcologyDefinition, Integer> profiles = new LinkedHashMap<>();
            boolean separateGeneral = tag.contains("GeologicalGeneralVotes", net.minecraft.nbt.Tag.TAG_INT);
            int general = tag.getInt("GeologicalGeneralVotes");
            int total = Math.max(0, general);
            if (total > MAX_VOTES) return new EncounterEcology(Map.of(), UNMAPPED);
            if (general > 0) profiles.put(GENERAL, general);
            for (String key : habitats.getAllKeys().stream().sorted().toList()) {
                ResourceLocation id = ResourceLocation.tryParse(key);
                GeologicalDefinition habitat = id == null || (!separateGeneral && GENERAL_ID.equals(id)) ? null : geology.get(id);
                int count = habitats.getInt(key);
                if (count <= 0) continue;
                if (count > MAX_VOTES - total) return new EncounterEcology(Map.of(), UNMAPPED);
                total += count;
                profiles.merge(habitat == null || habitat.encounter() == null ? GENERAL : habitat.encounter(), count, Integer::sum);
            }
            return new EncounterEcology(profiles, UNMAPPED);
        }
        if (!tag.contains("BlendPrimary")) return null; // Existing native encounter.
        ResourceLocation first = ResourceLocation.tryParse(tag.getString("BlendPrimary"));
        ResourceLocation second = ResourceLocation.tryParse(tag.getString("BlendSecondary"));
        EcologyDefinition primary = first == null ? null : legacy.get(first);
        if (primary == null) return new EncounterEcology(Map.of(), UNMAPPED);
        return new EncounterEcology(Map.of(), new EcologyRegistry.Blend(primary,
                second == null ? null : legacy.get(second), tag.getDouble("BlendWeight")));
    }
}
