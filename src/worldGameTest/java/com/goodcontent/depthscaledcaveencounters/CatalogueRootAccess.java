package com.goodcontent.depthscaledcaveencounters;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Mob;
import java.util.List;
import java.util.UUID;

/** NONSHIPPING same-module/package adapter. No authority implementation is shipped or globally installed. */
public final class CatalogueRootAccess {
    private CatalogueRootAccess() {}
    public static void verifyOwningModule(Module owner) {
        if (!owner.isNamed() || !DepthDirectorMod.MOD_ID.equals(owner.getName())
                || CatalogueRootAccess.class.getModule() != owner || CatalogueRootAccount.class.getModule() != owner)
            throw new IllegalStateException("Paid catalogue authority must remain in the owning nonshipping fixture module");
    }
    public static Runnable restoreGeologyAfterFixture() { return GeologicalRegistry.INSTANCE.restoreAfterFixture(); }

    // The standalone suite keeps its six native catalogues, but uses real bound rock tags and
    // the production sampler. The companion geology suite loads all ten shipping pack definitions.
    public static void installCadenceGeology(List<EcologyDefinition> ecologies) {
        var resources = new java.util.LinkedHashMap<ResourceLocation, com.google.gson.JsonElement>();
        var policies = resource("director_lineage_policies/native").getAsJsonObject("actors");
        for (EcologyDefinition ecology : ecologies) {
            var profile = resource("director_ecologies/" + ecology.id().getPath());
            profile.remove("noise_scale");
            profile.addProperty("maximize_directions", ecology.maximizeDirections());
            var roster = profile.remove("roster").getAsJsonArray();
            for (var raw : roster) {
                var entry = raw.getAsJsonObject();
                String id = entry.get("entity").getAsString();
                if (policies.has(id)) entry.add("offspring", policies.get(id));
                // Shared species must have a single limit across geological habitats. Use the stricter cap.
                if (id.equals("minecraft:spider")) entry.addProperty("maximum_per_encounter", 12);
            }
            var root = new com.google.gson.JsonObject();
            root.addProperty("schema_version", 2);
            root.addProperty("raw_rock_tag", "depth_scaled_cave_encounters_world_tests:" + ecology.id().getPath());
            root.add("encounter", profile);
            root.add("director", roster);
            resources.put(ecology.id(), root);
        }
        GeologicalRegistry.INSTANCE.apply(resources, null, null);
        GeologicalRegistry.INSTANCE.publishBoundTags();
        if (!GeologicalRegistry.INSTANCE.definitions().keySet().equals(resources.keySet()))
            throw new IllegalStateException("Cadence geology rejected: " + GeologicalRegistry.INSTANCE.reloadFailure());
    }

    private static com.google.gson.JsonObject resource(String name) {
        try (var in = CatalogueRootAccess.class.getResourceAsStream("/data/depth_scaled_cave_encounters/" + name + ".json")) {
            return com.google.gson.JsonParser.parseString(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (java.io.IOException ex) { throw new IllegalStateException(name, ex); }
    }

    public static net.minecraft.world.level.block.state.BlockState rock(ResourceLocation id) {
        var tag = GeologicalRegistry.INSTANCE.definitions().get(id).rocks();
        return net.minecraftforge.registries.ForgeRegistries.BLOCKS.getValues().stream()
                .map(net.minecraft.world.level.block.Block::defaultBlockState).filter(state -> state.is(tag)).findFirst().orElseThrow();
    }

    public record Outcome(boolean spawned, Mob mob, ResourceLocation entity, ResourceLocation selectedEntity,
                          UUID paidRoot, boolean nativeReplacement, boolean paidAndSameFamily) {}
    public static Outcome spawnAt(ServerLevel level, List<ServerPlayer> players, EcologyRegistry.Blend blend,
                                  double depth, RandomSource random, BlockPos position, boolean allowHeavy, int maximumCost) {
        try (var account = new CatalogueRootAccount(maximumCost)) {
            SpawnLocator.SpawnResult result = SpawnLocator.spawnAt(level, players, blend, depth, random, position,
                    allowHeavy, maximumCost, ignored -> true, account);
            if (result.spawned()) DirectorRuntime.INSTANCE.registerMob(result.mob());
            boolean paid = result.spawned() && result.cost() > 0 && account.spent() == result.cost()
                    && account.remaining() == maximumCost - result.cost()
                    && result.mob().getPersistentData().hasUUID("DepthDirectorLineage")
                    && result.mob().getPersistentData().getUUID("DepthDirectorLineage").equals(result.paidRoot());
            return new Outcome(result.spawned(), result.mob(), result.entity(), result.selectedEntity(),
                    result.paidRoot(), result.nativeReplacement(), paid);
        }
    }
}
