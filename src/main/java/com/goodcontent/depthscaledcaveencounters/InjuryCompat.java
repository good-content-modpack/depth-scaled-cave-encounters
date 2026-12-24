package com.goodcontent.depthscaledcaveencounters;

import com.goodcontent.deathsdoor.api.InjuryApi;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.fml.ModList;

final class InjuryCompat {
    private InjuryCompat() {}

    static int activeMaimCount(Player player) {
        return ModList.get().isLoaded("deaths_door") ? InjuryApi.activeMaimCount(player) : 0;
    }

    static float semanticHealth(Player player) {
        return ModList.get().isLoaded("deaths_door") ? InjuryApi.semanticHealth(player) : player.getHealth();
    }
}
