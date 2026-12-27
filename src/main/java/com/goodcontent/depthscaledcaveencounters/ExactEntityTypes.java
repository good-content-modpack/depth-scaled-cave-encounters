package com.goodcontent.depthscaledcaveencounters;

import java.util.function.Function;
import java.util.function.Predicate;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityType;
import net.minecraftforge.registries.ForgeRegistries;

/** A default registry value is not evidence that an optional recruit is installed. */
final class ExactEntityTypes {
    private ExactEntityTypes() {}

    static EntityType<?> resolve(ResourceLocation id) {
        var registry = ForgeRegistries.ENTITY_TYPES;
        return present(id, registry::containsKey, registry::getValue);
    }

    static <T> T present(ResourceLocation id, Predicate<ResourceLocation> contains, Function<ResourceLocation,T> find) {
        return contains.test(id) ? find.apply(id) : null;
    }
}
