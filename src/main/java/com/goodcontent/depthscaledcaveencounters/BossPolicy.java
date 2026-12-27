package com.goodcontent.depthscaledcaveencounters;

import net.minecraft.resources.ResourceLocation;

import java.util.Map;

/** One roll at surge admission, never a roll per packet, direction, player or failed placement. */
final class BossPolicy {
    static final double MIN_DEPTH = 0.50;
    static final int COOLDOWN = 30 * 60 * 20;
    static final int RECOVERY = 5 * 60 * 20;
    static final ResourceLocation LIFESTEALER = bic("lifestealer");
    static final ResourceLocation TRUE_FORM = bic("lifestealer_true_form");
    private static final Map<ResourceLocation, ResourceLocation> WARNINGS = Map.of(
            LIFESTEALER, bic("lifestealer_scream_ap"),
            bic("missioner"), bic("missionary_alert"),
            bic("nightmare_stalker"), bic("stalker_roar_distant"));

    private BossPolicy() {}

    static ResourceLocation bic(String path) { return new ResourceLocation("born_in_chaos_v1", path); }
    static ResourceLocation warning(ResourceLocation actor) { return WARNINGS.get(actor); }
    static boolean isBoss(ResourceLocation actor) { return TRUE_FORM.equals(actor) || WARNINGS.containsKey(actor); }

    static double chance(double depth) {
        if (!(depth >= MIN_DEPTH)) return 0;
        return depth <= .75 ? DepthMath.lerp(.005, .035, (depth - MIN_DEPTH) * 4)
                : DepthMath.lerp(.035, .20, Math.min(1, (depth - .75) * 4));
    }

    static boolean accepts(ResourceLocation boss, EcologyDefinition.Entry candidate) {
        return boss == null ? candidate.role() != EcologyDefinition.Role.BOSS && !isBoss(candidate.entity())
                : candidate.role() == EcologyDefinition.Role.BOSS && candidate.entity().equals(boss);
    }

    static DirectorPolicy.Profile profile(DirectorPolicy.Profile ordinary, int warningSeconds) {
        return new DirectorPolicy.Profile(warningSeconds * 20, ordinary.surgeTicks(), RECOVERY,
                ordinary.budgetPerPlayer(), 1, ordinary.packetIntervalTicks(), false);
    }
}
