package com.goodcontent.depthscaledcaveencounters;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.FileToIdConverter;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.SimpleJsonResourceReloadListener;
import net.minecraft.util.RandomSource;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraftforge.registries.ForgeRegistries;

import java.io.IOException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/** One snapshot for encounter timing, audio and local rosters, published after block tag binding. */
final class GeologicalRegistry extends SimpleJsonResourceReloadListener {
    private static final Gson GSON = new Gson();
    private static final String DIRECTORY = "geological_ecologies";
    static final GeologicalRegistry INSTANCE = new GeologicalRegistry();
    private volatile Snapshot snapshot = Snapshot.EMPTY;
    private volatile Map<ResourceLocation, GeologicalDefinition> pending;
    private final Map<ResourceKey<Level>, TickCache> caches = new LinkedHashMap<>();
    private volatile String reloadFailure = "none";

    private GeologicalRegistry() { super(GSON, DIRECTORY); }

    @Override protected Map<ResourceLocation, JsonElement> prepare(ResourceManager manager, ProfilerFiller profiler) {
        // The vanilla JSON listener logs and drops malformed resources. Keep their IDs so
        // apply can distinguish a broken input from an intentional datapack removal.
        var paths = FileToIdConverter.json(DIRECTORY);
        Map<ResourceLocation, JsonElement> resources = new LinkedHashMap<>();
        paths.listMatchingResources(manager).forEach((path, resource) -> {
            ResourceLocation id = paths.fileToId(path);
            try (var reader = resource.openAsReader()) {
                JsonElement input = GSON.fromJson(reader, JsonElement.class);
                resources.put(id, input == null ? JsonNull.INSTANCE : input);
            } catch (IOException | RuntimeException failure) {
                resources.put(id, JsonNull.INSTANCE);
                DepthDirectorMod.LOGGER.warn("Unreadable geological resource {}", path, failure);
            }
        });
        return resources;
    }

    static Map<ResourceLocation, GeologicalDefinition> parseDefinitions(Map<ResourceLocation, JsonElement> resources,
            java.util.function.BiFunction<ResourceLocation, com.google.gson.JsonObject, GeologicalDefinition> decode) {
        Map<ResourceLocation, GeologicalDefinition> parsed = new LinkedHashMap<>();
        resources.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry -> {
            if (!entry.getValue().isJsonObject())
                throw new IllegalArgumentException("Unreadable geological definition: " + entry.getKey());
            parsed.put(entry.getKey(), decode.apply(entry.getKey(), entry.getValue().getAsJsonObject()));
        });
        validatePolicies(parsed);
        return Collections.unmodifiableMap(parsed);
    }

    @Override protected void apply(Map<ResourceLocation, JsonElement> resources, ResourceManager manager, ProfilerFiller profiler) {
        try {
            var parsed = parseDefinitions(resources, GeologicalDefinition::parse);
            pending = parsed;
            if (parsed.isEmpty()) publishBoundTags();
        } catch (RuntimeException failure) {
            pending = null;
            reloadFailure = failure.toString();
            DepthDirectorMod.LOGGER.error("Geological reload rejected; retaining last valid snapshot", failure);
        }
    }

    private static Map<ResourceLocation, GeologicalDefinition.Entry> validatePolicies(Map<ResourceLocation, GeologicalDefinition> definitions) {
        Map<ResourceLocation, GeologicalDefinition.Entry> canonical = new LinkedHashMap<>();
        definitions.values().forEach(definition -> {
            for (List<GeologicalDefinition.Entry> roster : List.of(definition.ordinary(), definition.director())) {
                java.util.Set<ResourceLocation> seen = new java.util.HashSet<>();
                roster.forEach(entry -> {
                    ResourceLocation id = entry.roster().entity();
                    if (!seen.add(id)) throw new IllegalArgumentException("Duplicate entity in " + definition.id() + ": " + id);
                    GeologicalDefinition.Offspring nativePolicy = NativeLineagePolicies.get(id);
                    if (!nativePolicy.equals(GeologicalDefinition.Offspring.NONE) && !nativePolicy.equals(entry.offspring()))
                        throw new IllegalArgumentException("Pinned native offspring envelope differs for " + id);
                    GeologicalDefinition.Entry previous = canonical.putIfAbsent(id, entry);
                    if (previous != null && !previous.sameLimits(entry))
                        throw new IllegalArgumentException("Inconsistent shared species limits/lineage: " + id);
                });
            }
        });
        return canonical;
    }

    synchronized void publishBoundTags() {
        Map<ResourceLocation, GeologicalDefinition> definitions = pending;
        if (definitions == null) return;
        pending = null;
        try {
            Map<Block, GeologicalDefinition> byBlock = new LinkedHashMap<>();
            for (GeologicalDefinition definition : definitions.values()) {
                if (definition.encounter() != null) {
                    for (ResourceLocation sound : definition.encounter().warningSounds())
                        if (!ForgeRegistries.SOUND_EVENTS.containsKey(sound))
                            throw new IllegalArgumentException("Unknown warning sound in " + definition.id() + ": " + sound);
                }
                int count = 0;
                for (Block block : ForgeRegistries.BLOCKS.getValues()) {
                    if (!block.defaultBlockState().is(definition.rocks())) continue;
                    GeologicalDefinition previous = byBlock.putIfAbsent(block, definition);
                    if (previous != null) throw new IllegalArgumentException("Overlapping raw rock tags: "
                            + definition.id() + "/" + previous.id() + " at " + ForgeRegistries.BLOCKS.getKey(block));
                    count++;
                }
                if (count == 0) throw new IllegalArgumentException("Empty/unresolved raw rock tag: " + definition.rocks().location());
            }
            Map<ResourceLocation, GeologicalDefinition.Entry> canonical = validatePolicies(definitions);
            canonical.forEach((id, entry) -> {
                if (entry.roster().role() == EcologyDefinition.Role.BOSS && (!ForgeRegistries.ENTITY_TYPES.containsKey(id)
                        || !ForgeRegistries.SOUND_EVENTS.containsKey(BossPolicy.warning(id))))
                    throw new IllegalArgumentException("Missing boss actor or warning: " + id);
                if (!ForgeRegistries.ENTITY_TYPES.containsKey(id))
                    DepthDirectorMod.LOGGER.warn("Optional geological entity absent: {}", id);
                else if (ForgeRegistries.ENTITY_TYPES.getValue(id).is(SpawnLocator.DENIED))
                    throw new IllegalArgumentException("Director-denied entity in geological roster: " + id);
            });
            snapshot = new Snapshot(definitions, Map.copyOf(byBlock), Map.copyOf(canonical));
            reloadFailure = "none";
            clearCache();
            DepthDirectorMod.LOGGER.info("Published {} geological habitats, {} raw rocks, {} species",
                    definitions.size(), byBlock.size(), canonical.size());
        } catch (RuntimeException failure) {
            reloadFailure = failure.toString();
            DepthDirectorMod.LOGGER.error("Geological tags rejected; retaining last valid snapshot", failure);
        }
    }

    synchronized void clearCache() { caches.clear(); }

    // The isolated qualification scenarios temporarily publish controlled geological data.
    synchronized Runnable restoreAfterFixture() {
        Snapshot saved = snapshot;
        var queued = pending;
        String failure = reloadFailure;
        return () -> {
            synchronized (this) {
                snapshot = saved;
                pending = queued;
                reloadFailure = failure;
                clearCache();
            }
        };
    }

    // Last-known-good reload protection must not leak rock tags or profiles between integrated worlds.
    synchronized void serverStopped() {
        pending = null;
        snapshot = Snapshot.EMPTY;
        reloadFailure = "none";
        clearCache();
    }
    String reloadFailure() { return reloadFailure; }
    Map<ResourceLocation, GeologicalDefinition> definitions() { return snapshot.definitions(); }

    boolean isHeavy(ResourceLocation entity) {
        GeologicalDefinition.Entry entry = snapshot.canonical().get(entity);
        return entry != null && entry.roster().role().exclusive();
    }

    GeologicalDefinition.Offspring offspring(ResourceLocation entity) {
        GeologicalDefinition.Entry entry = snapshot.canonical().get(entity);
        return entry == null ? NativeLineagePolicies.get(entity) : entry.offspring();
    }

    Sample sample(ServerLevel level, BlockPos position) {
        if (!controlled(level, position)) return new Sample(Map.of(), 0, "outside_controlled_overworld");
        Snapshot current = snapshot;
        if (current.definitions().isEmpty()) return new Sample(Map.of(), 0, "no_geological_definitions");
        TickCache cache = caches.computeIfAbsent(level.dimension(), ignored -> new TickCache());
        if (cache.tick != level.getGameTime()) { cache.samples.clear(); cache.tick = level.getGameTime(); }
        return cache.samples.computeIfAbsent(position.immutable(), ignored -> {
            Map<GeologicalDefinition, Integer> votes = new LinkedHashMap<>();
            for (int x : GeologyWeights.OFFSETS) for (int y : GeologyWeights.OFFSETS) for (int z : GeologyWeights.OFFSETS) {
                BlockPos sample = position.offset(x, y, z);
                if (sample.getY() < level.getMinBuildHeight() || sample.getY() >= level.getMaxBuildHeight() || !level.hasChunkAt(sample)) continue;
                GeologicalDefinition definition = current.blocks().get(level.getBlockState(sample).getBlock());
                if (definition != null) votes.merge(definition, 1, Integer::sum);
            }
            int count = votes.values().stream().mapToInt(Integer::intValue).sum();
            return new Sample(Collections.unmodifiableMap(votes), count,
                    count < GeologyWeights.MINIMUM_SAMPLES ? "insufficient_mapped_rock" : "none");
        });
    }

    static boolean controlled(ServerLevel level, BlockPos position) {
        return level.dimension() == Level.OVERWORLD && level.hasChunkAt(position)
                && DepthMath.isControlled(position.getY(), DirectorRuntime.controlCeiling(level, position));
    }

    static double depth(ServerLevel level, BlockPos position) {
        return DepthMath.depthFactor(position.getY(), DirectorRuntime.controlCeiling(level, position), level.getMinBuildHeight());
    }

    Choice chooseDirector(ServerLevel level, BlockPos position, RandomSource random,
                          boolean allowHeavy, int maximumCost, Predicate<EcologyDefinition.Entry> selectable) {
        Sample sample = sample(level, position);
        if (!sample.mapped()) return null;
        double depth = depth(level, position); // Spawn position, not group average, gates species.
        Map<GeologicalDefinition, List<GeologicalDefinition.Entry>> eligible = new LinkedHashMap<>();
        sample.votes().forEach((habitat, votes) -> {
            List<GeologicalDefinition.Entry> entries = habitat.director().stream()
                    .filter(GeologicalRegistry::usable).filter(e -> e.eligible(level, position, depth))
                    .filter(e -> allowHeavy || !e.roster().role().exclusive())
                    .filter(e -> e.roster().cost() + e.offspring().credits() <= maximumCost)
                    .filter(e -> selectable.test(e.roster())).toList();
            if (!entries.isEmpty()) eligible.put(habitat, entries);
        });
        if (eligible.isEmpty()) return null;
        int roll = random.nextInt(eligible.keySet().stream().mapToInt(sample.votes()::get).sum());
        GeologicalDefinition selected = null;
        for (GeologicalDefinition habitat : eligible.keySet()) {
            roll -= sample.votes().get(habitat);
            if (roll < 0) { selected = habitat; break; }
        }
        List<GeologicalDefinition.Entry> entries = eligible.get(selected);
        roll = random.nextInt(entries.stream().mapToInt(e -> e.roster().selectionWeight()).sum());
        for (GeologicalDefinition.Entry entry : entries) {
            roll -= entry.roster().selectionWeight();
            if (roll < 0) return new Choice(selected.id(), entry);
        }
        throw new IllegalStateException("Geological draw lost probability mass");
    }

    private static boolean usable(GeologicalDefinition.Entry entry) {
        if (!ForgeRegistries.ENTITY_TYPES.containsKey(entry.roster().entity())) return false;
        EntityType<?> type = ForgeRegistries.ENTITY_TYPES.getValue(entry.roster().entity());
        return type != null && !type.is(SpawnLocator.DENIED) && (type.getCategory() == MobCategory.MONSTER
                || (entry.roster().role() == EcologyDefinition.Role.HEAVY && type.getCategory() == MobCategory.CREATURE));
    }

    record Choice(ResourceLocation habitat, GeologicalDefinition.Entry entry) {}
    record Sample(Map<GeologicalDefinition, Integer> votes, int mappedSamples, String fallback) {
        boolean mapped() { return fallback.equals("none"); }
        String label() {
            return votes.entrySet().stream().map(e -> e.getKey().id() + ":" + e.getValue())
                    .collect(java.util.stream.Collectors.joining(","));
        }
    }
    private record Snapshot(Map<ResourceLocation, GeologicalDefinition> definitions,
                            Map<Block, GeologicalDefinition> blocks,
                            Map<ResourceLocation, GeologicalDefinition.Entry> canonical) {
        static final Snapshot EMPTY = new Snapshot(Map.of(), Map.of(), Map.of());
    }
    private static final class TickCache {
        long tick = Long.MIN_VALUE;
        final Map<BlockPos, Sample> samples = new LinkedHashMap<>();
    }
}
